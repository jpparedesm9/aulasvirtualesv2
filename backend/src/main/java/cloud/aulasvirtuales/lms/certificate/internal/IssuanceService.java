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
 * Issue, regenerate and revoke certificates (spec front C §6). Each issuance: the course's template (reads its images) → current data →
 * PDF → {@link Assets#store} (private file, its row is confirmed separately) → certificate row and notice in its own short
 * transaction. If the row never gets inserted, the stored PDF is deleted before the error propagates (Ruling 3): neither row nor file remains.
 * A code that already exists (here or in another institution) aborts nothing: it is retried with another, up to {@value #MAX_CODE_ATTEMPTS} times.
 *
 * {@link #issue}, {@link #regenerate} and {@link #revoke} do not check permissions (the jobs, which have no user, use them too); the
 * {@code …ByHand} methods and the bulk orders are the API's: {@code certificate:issue} on the course and, for a restricted
 * teacher, only their students ({@link CourseGroups#visibleStudents}, Ruling 14); revoking requires {@code certificate:manage}.
 * None of them looks at the closed period (spec §10).
 */
@Service
public class IssuanceService {

    static final int MAX_CODE_ATTEMPTS = 5;
    static final int MAX_TEXT = 500;
    /** At most this many chosen people in a bulk order. */
    static final int MAX_ORDER_USERS = 500;

    /** Progress of a bulk order: {@code status} PENDING, RUNNING or DONE; {@code total}: people it covers. */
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
    /** Each write has its own transaction: a failure does not drag down the caller (e.g. the job processing the queue). */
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
     * Hand issuance for one person, whether or not they qualify (spec §6.1). Permission (403), then they must be a student of the course in any enrolment
     * state and visible to the issuer (404), then type and grade (422), then they must not already have a current one of that type (409).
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
     * Issues the certificate and notifies the person. It checks neither permissions nor whether they qualify: the caller did. 409
     * {@code CERTIFICATE_ALREADY_ISSUED} if they already have a current one of that type in the course; 404 if the course or the person do not exist.
     * {@code actorOrNull} null = automatic issuance.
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

    /** Regenerate from course management: the certificate must belong to that course and to someone the caller sees (otherwise, 404). */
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
     * Rebuilds the PDF with the course's current template and the person's current data, with the same code and issue date (spec
     * §6.3), and the grade it was issued with (Ruling 33: an issued certificate does not change grade); deletes the previous PDF (the row
     * right away, the file after confirming). It does not notify. 409 {@code CERTIFICATE_REVOKED} if it is revoked;
     * 404 if it does not exist or its course or its person were already deleted (there is no current data to rebuild it with).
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

    /** Revoke from administration: {@code certificate:manage}, then reason (422), then it must exist (404). */
    public void revokeByHand(UUID certificateId, String reason) {
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.CERTIFICATE_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
        revoke(certificateId, reason, me);
    }

    /**
     * Function: revoke
     *
     * Revokes with a reason (1 to {@value #MAX_TEXT} characters; otherwise, 422): keeps the record, the code and the PDF (spec §6.4). It does not notify.
     * 404 if it does not exist; 409 {@code CERTIFICATE_REVOKED} if it was already revoked. It works even if the course was deleted.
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
     * Bulk order for the job ({@link CertificateJobs#processOrders}); returns its id. Permission (403), then values (422):
     * {@code kind} {@code ISSUE_QUALIFIED} or {@code REGENERATE}, optional {@code type} (null = both), optional {@code userIds}
     * (null = the whole course; at most {@value #MAX_ORDER_USERS}). The people are fixed now, among the students the requester
     * sees ({@link CourseGroups#visibleStudents}, Ruling 14): to issue, those who meet some requested type and have no
     * certificate of that type, current or revoked; to regenerate, those who have a current one of that type. With nobody, it is born finished.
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

    /** Progress of a course order: {@code certificate:issue} (403); for another course or a nonexistent one, 404. */
    @Transactional(readOnly = true)
    public OrderView order(UUID courseId, UUID orderId) {
        requireIssue(currentUser(), courses.require(courseId));
        OrderStore.Order o = orders.find(orderId).filter(x -> courseId.equals(x.courseId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new OrderView(o.status(), o.done(), o.failed(), o.userIds().size());
    }

    /** Those who meet some type (the requested one or both) for which they have no certificate in the course, current or revoked. */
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

    /** Deletes a PDF that never ended up linked to a certificate; if it fails, it is only logged (it does not mask the original error). */
    private void discard(UUID pdf) {
        try {
            assets.delete(pdf);
        } catch (RuntimeException e) {
            log.warn("No se pudo borrar el PDF de certificado {} que quedó sin certificado", pdf, e);
        }
    }

    /** «Certificate issued» notice with the type in the recipient's language and the course name. */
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

    /** 404 if they are not a student of the course (any enrolment state) or the caller, restricted to their parallel groups, does not see them. */
    private void requireVisibleStudent(UUID me, UUID courseId, UUID userId) {
        if (!enrollments.isStudentAnyState(userId, courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (groups.isRestricted(me, courseId) && !groups.visibleStudents(me, courseId, List.of(userId)).contains(userId)) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
