package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateEvaluator.ParticipantStatus;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.Issued;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.NewIssued;
import cloud.aulasvirtuales.lms.certificate.internal.SnapshotBuilder.Built;
import cloud.aulasvirtuales.lms.certificate.internal.SnapshotBuilder.Facts;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateService.ResolvedTemplate;
import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateRenderer;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest.Visibility;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: IssuanceService
 *
 * Emitir, regenerar y revocar certificados (spec frente C §6). Cada emisión: plantilla del curso (lee sus imágenes) → datos actuales →
 * PDF → {@link Assets#store} (archivo privado, su fila se confirma aparte) → fila del certificado y aviso en una transacción propia y
 * corta. Si la fila no llega a insertarse, el PDF guardado se borra antes de propagar el error (Ruling 3): no queda ni fila ni archivo.
 * Un código que ya existe (aquí o en otra institución) no aborta nada: se reintenta con otro, hasta {@value #MAX_CODE_ATTEMPTS} veces.
 *
 * {@link #issue}, {@link #regenerate} y {@link #revoke} no comprueban permisos (los usan también los trabajos, sin usuario); los
 * métodos {@code …ByHand} y las órdenes en bloque son los de la API: {@code certificate:issue} en el curso y, para un docente
 * restringido, solo sus estudiantes ({@link CourseGroups#visibleStudents}, Ruling 14); revocar pide {@code certificate:manage}.
 * Ninguno mira el periodo cerrado (spec §10).
 */
@Service
public class IssuanceService {

    static final int MAX_CODE_ATTEMPTS = 5;
    static final int MAX_TEXT = 500;
    /** Como mucho estas personas elegidas en una orden en bloque. */
    static final int MAX_ORDER_USERS = 500;

    /** Avance de una orden en bloque: {@code status} PENDING, RUNNING o DONE; {@code total}: personas que abarca. */
    public record OrderView(String status, int done, int failed, int total) { }

    private static final Logger log = LoggerFactory.getLogger(IssuanceService.class);
    private static final Locale DEFAULT_LOCALE = Locale.forLanguageTag("es");

    private final TemplateService templates;
    private final SnapshotBuilder snapshots;
    private final IssuedStore store;
    private final CodeGenerator codes;
    private final Assets assets;
    private final Notifications notifications;
    private final Messages messages;
    private final UserAccounts accounts;
    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final CourseGroups groups;
    private final CertificateClock clock;
    private final CertificateConfigStore configs;
    private final CertificateEvaluator evaluator;
    private final OrderStore orders;
    private final CertificateRenderer renderer = new CertificateRenderer();
    /** Transacción propia de cada escritura: un fallo no arrastra a quien llama (p. ej. el trabajo que procesa la cola). */
    private final TransactionTemplate write;

    IssuanceService(TemplateService templates, SnapshotBuilder snapshots, IssuedStore store, CodeGenerator codes, Assets assets,
                    Notifications notifications, Messages messages, UserAccounts accounts, Courses courses, Permissions permissions,
                    Enrollments enrollments, CourseGroups groups, CertificateClock clock, CertificateConfigStore configs,
                    CertificateEvaluator evaluator, OrderStore orders, PlatformTransactionManager txm) {
        this.templates = templates;
        this.snapshots = snapshots;
        this.store = store;
        this.codes = codes;
        this.assets = assets;
        this.notifications = notifications;
        this.messages = messages;
        this.accounts = accounts;
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.groups = groups;
        this.clock = clock;
        this.configs = configs;
        this.evaluator = evaluator;
        this.orders = orders;
        this.write = new TransactionTemplate(txm);
        this.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Function: issueByHand
     *
     * Emisión a mano de una persona, cumpla o no (spec §6.1). Permiso (403), luego que sea estudiante del curso con cualquier estado de
     * matrícula y que quien emite la vea (404), luego tipo y nota (422), luego que no tenga ya uno vigente de ese tipo (409).
     */
    public IssuedRef issueByHand(UUID courseId, UUID userId, String type, String note) {
        UUID me = currentUser();
        requireIssue(me, courses.require(courseId));
        if (userId == null) throw new DomainException(ErrorCode.VALIDATION);
        requireVisibleStudent(me, courseId, userId);
        CertificateType t = CertificateType.parse(type);
        String trimmed = note == null || note.isBlank() ? null : note.trim();
        if (trimmed != null && trimmed.length() > MAX_TEXT) throw new DomainException(ErrorCode.VALIDATION);
        return issue(courseId, userId, t, true, trimmed, me);
    }

    /**
     * Function: issue
     *
     * Emite el certificado y avisa a la persona. No comprueba permisos ni si cumple: quien llama lo hizo. 409
     * {@code CERTIFICATE_ALREADY_ISSUED} si ya tiene uno vigente de ese tipo en el curso; 404 si el curso o la persona no existen.
     * {@code actorOrNull} nulo = emisión automática.
     */
    public IssuedRef issue(UUID courseId, UUID userId, CertificateType type, boolean manual, String note, UUID actorOrNull) {
        if (store.hasValid(courseId, userId, type)) throw new DomainException(ErrorCode.CERTIFICATE_ALREADY_ISSUED);
        ResolvedTemplate template = templates.forCourse(courseId);
        Facts facts = snapshots.facts(courseId, userId, type);
        Instant issuedAt = clock.now().truncatedTo(ChronoUnit.MICROS);
        for (int attempt = 1; attempt <= MAX_CODE_ATTEMPTS; attempt++) {
            String code = codes.next();
            Built built = snapshots.build(facts, template, type, code, issuedAt);
            UUID pdf = storePdf(built, code);
            UUID id = UUID.randomUUID();
            Boolean inserted;
            try {
                inserted = write.execute(s -> {
                    if (!store.insert(new NewIssued(id, courseId, userId, type, code, issuedAt, actorOrNull, manual, note,
                            built.snapshotJson(), pdf))) {
                        return false;
                    }
                    notifyIssued(userId, type, facts.courseName(), courseId, actorOrNull);
                    return true;
                });
            } catch (DuplicateKeyException e) {
                discard(pdf);
                throw new DomainException(ErrorCode.CERTIFICATE_ALREADY_ISSUED);
            } catch (RuntimeException e) {
                discard(pdf);
                throw e;
            }
            if (Boolean.TRUE.equals(inserted)) return new IssuedRef(id, code, "VALID", issuedAt);
            discard(pdf);
            log.info("Código de certificado repetido en el intento {}; se prueba con otro", attempt);
        }
        throw new IllegalStateException("Sin código de certificado libre tras " + MAX_CODE_ATTEMPTS + " intentos");
    }

    /** Regenerar desde la gestión del curso: el certificado tiene que ser de ese curso y de alguien que quien llama ve (si no, 404). */
    public IssuedRef regenerateByHand(UUID courseId, UUID certificateId) {
        UUID me = currentUser();
        requireIssue(me, courses.require(courseId));
        Issued c = store.find(certificateId).filter(i -> courseId.equals(i.courseId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (c.userId() == null || (groups.isRestricted(me, courseId) && !groups.visibleStudents(me, courseId, List.of(c.userId()))
                .contains(c.userId()))) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        return regenerate(certificateId, me);
    }

    /**
     * Function: regenerate
     *
     * Rehace el PDF con la plantilla actual del curso y los datos actuales de la persona, con el mismo código y fecha de emisión (spec
     * §6.3), y la nota con la que se emitió (Ruling 33: un certificado emitido no cambia de nota); borra el PDF anterior (la fila ya, el archivo tras confirmar). No avisa. 409 {@code CERTIFICATE_REVOKED} si está revocado;
     * 404 si no existe o su curso o su persona ya se borraron (no hay datos actuales con los que rehacerlo).
     */
    public IssuedRef regenerate(UUID certificateId, UUID actor) {
        Issued c = store.find(certificateId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (c.revoked()) throw new DomainException(ErrorCode.CERTIFICATE_REVOKED);
        if (c.courseId() == null || c.userId() == null) throw new DomainException(ErrorCode.NOT_FOUND);
        ResolvedTemplate template = templates.forCourse(c.courseId());
        Facts facts = snapshots.regenerationFacts(c.courseId(), c.userId(), c.type(), store.printedGrade(c.id()));
        Built built = snapshots.build(facts, template, c.type(), c.code(), c.issuedAt());
        UUID pdf = storePdf(built, c.code());
        Boolean replaced;
        try {
            replaced = write.execute(s -> {
                Optional<Issued> current = store.lock(certificateId).filter(i -> !i.revoked());
                if (current.isEmpty() || !store.replace(certificateId, built.snapshotJson(), pdf, actor)) return false;
                UUID old = current.get().pdfAssetId();
                if (old != null) assets.delete(old);
                return true;
            });
        } catch (RuntimeException e) {
            discard(pdf);
            throw e;
        }
        if (!Boolean.TRUE.equals(replaced)) {
            discard(pdf);
            throw new DomainException(ErrorCode.CERTIFICATE_REVOKED);
        }
        return new IssuedRef(c.id(), c.code(), "VALID", c.issuedAt());
    }

    /** Revocar desde la administración: {@code certificate:manage}, luego motivo (422), luego que exista (404). */
    public void revokeByHand(UUID certificateId, String reason) {
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.CERTIFICATE_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
        revoke(certificateId, reason, me);
    }

    /**
     * Function: revoke
     *
     * Revoca con motivo (1 a {@value #MAX_TEXT} caracteres; si no, 422): conserva el registro, el código y el PDF (spec §6.4). No avisa.
     * 404 si no existe; 409 {@code CERTIFICATE_REVOKED} si ya lo estaba. Funciona aunque el curso se haya borrado.
     */
    public void revoke(UUID certificateId, String reason, UUID actor) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_TEXT) throw new DomainException(ErrorCode.VALIDATION);
        Boolean done = write.execute(s -> {
            if (store.find(certificateId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
            return store.revoke(certificateId, trimmed, actor);
        });
        if (!Boolean.TRUE.equals(done)) throw new DomainException(ErrorCode.CERTIFICATE_REVOKED);
    }

    /**
     * Function: createOrder
     *
     * Orden en bloque para el trabajo ({@link CertificateJobs#processOrders}); devuelve su id. Permiso (403), luego valores (422):
     * {@code kind} {@code ISSUE_QUALIFIED} o {@code REGENERATE}, {@code type} opcional (nulo = los dos), {@code userIds} opcional
     * (nulo = todo el curso; como mucho {@value #MAX_ORDER_USERS}). Las personas se fijan ahora, entre los estudiantes que quien pide
     * ve ({@link CourseGroups#visibleStudents}, Ruling 14): para emitir, las que cumplen algún tipo pedido y no tienen ningún
     * certificado de ese tipo, vigente ni revocado; para regenerar, las que tienen alguno vigente de ese tipo. Sin nadie, nace terminada.
     */
    @Transactional
    public UUID createOrder(UUID courseId, String kind, String type, List<UUID> userIds) {
        UUID me = currentUser();
        requireIssue(me, courses.require(courseId));
        OrderStore.Kind k = OrderStore.Kind.parse(kind);
        CertificateType t = type == null ? null : CertificateType.parse(type);
        if (userIds != null && (userIds.size() > MAX_ORDER_USERS || userIds.contains(null))) throw new DomainException(ErrorCode.VALIDATION);
        Collection<UUID> asked = userIds == null ? enrollments.studentIdsAnyState(courseId) : new LinkedHashSet<>(userIds);
        Set<UUID> visible = groups.visibleStudents(me, courseId, asked);
        List<UUID> people = asked.stream().filter(visible::contains).toList();
        List<UUID> targets = k == OrderStore.Kind.ISSUE_QUALIFIED ? qualifiedWithoutCertificate(courseId, people, t)
                : store.valid(courseId, people, t).stream().map(Issued::userId).distinct().toList();
        UUID id = UUID.randomUUID();
        orders.create(id, courseId, k, t, targets, me);
        return id;
    }

    /** Avance de una orden del curso: {@code certificate:issue} (403); de otro curso o inexistente, 404. */
    @Transactional(readOnly = true)
    public OrderView order(UUID courseId, UUID orderId) {
        requireIssue(currentUser(), courses.require(courseId));
        OrderStore.Order o = orders.find(orderId).filter(x -> courseId.equals(x.courseId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new OrderView(o.status(), o.done(), o.failed(), o.userIds().size());
    }

    /** Quienes cumplen algún tipo (el pedido o los dos) del que no tienen ningún certificado en el curso, vigente ni revocado. */
    private List<UUID> qualifiedWithoutCertificate(UUID courseId, List<UUID> people, CertificateType only) {
        if (people.isEmpty()) return List.of();
        CertificateConfig config = configs.find(courseId).orElseGet(() -> CertificateConfig.disabled(courseId));
        Map<UUID, ParticipantStatus> statuses = evaluator.evaluate(config, people, clock.now());
        Map<UUID, Set<CertificateType>> had = store.issuedTypes(courseId, people);
        List<UUID> out = new ArrayList<>();
        for (UUID user : people) {
            ParticipantStatus s = statuses.get(user);
            Set<CertificateType> mine = had.getOrDefault(user, Set.of());
            boolean participation = (only == null || only == CertificateType.PARTICIPATION) && s.participation() == Outcome.QUALIFIED
                    && !mine.contains(CertificateType.PARTICIPATION);
            boolean approval = (only == null || only == CertificateType.APPROVAL) && s.approval() == Outcome.QUALIFIED
                    && !mine.contains(CertificateType.APPROVAL);
            if (participation || approval) out.add(user);
        }
        return out;
    }

    private UUID storePdf(Built built, String code) {
        byte[] pdf = renderer.render(built.render());
        return assets.store(pdf, new ImportRequest("certificado-" + code + ".pdf", "application/pdf", AssetPurpose.CERTIFICATE,
                Visibility.PRIVATE, null)).id();
    }

    /** Borra un PDF que no llegó a quedar ligado a un certificado; si falla, solo se registra (no tapa el error original). */
    private void discard(UUID pdf) {
        try {
            assets.delete(pdf);
        } catch (RuntimeException e) {
            log.warn("No se pudo borrar el PDF de certificado {} que quedó sin certificado", pdf, e);
        }
    }

    /** Aviso «certificado emitido» con el tipo en el idioma de quien lo recibe y el nombre del curso. */
    private void notifyIssued(UUID userId, CertificateType type, String courseName, UUID courseId, UUID actor) {
        Locale locale = accounts.findById(userId).map(UserAccount::locale).filter(l -> !l.isBlank()).map(Locale::forLanguageTag)
                .orElse(DEFAULT_LOCALE);
        String typeName = messages.get(locale, "certificate.type." + type.name());
        notifications.publish(new NotificationRequest(CertificateNotificationTypes.ISSUED, List.of(userId), actor, courseId,
                List.of(NotificationRequest.clampParam(typeName), NotificationRequest.clampParam(courseName)),
                CertificateNotificationTypes.LINK));
    }

    private void requireIssue(UUID me, CourseView course) {
        if (!permissions.has(me, Capabilities.CERTIFICATE_ISSUE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    /** 404 si no es estudiante del curso (cualquier estado de matrícula) o quien llama, restringido a sus paralelos, no lo ve. */
    private void requireVisibleStudent(UUID me, UUID courseId, UUID userId) {
        if (!enrollments.isStudentAnyState(userId, courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (groups.isRestricted(me, courseId) && !groups.visibleStudents(me, courseId, List.of(userId)).contains(userId)) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
