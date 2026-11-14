package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.scorm.ScormAttemptFinished;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.ScoRow;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAccess.Ctx;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.Config;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAttemptStore.AttemptRow;
import cloud.aulasvirtuales.lms.scorm.internal.ScormRules.Window;
import cloud.aulasvirtuales.lms.scorm.internal.TrackStore.TrackRow;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.LaunchPaths;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScoKind;
import cloud.aulasvirtuales.lms.scorm.internal.track.CmiNormalizer;
import cloud.aulasvirtuales.lms.scorm.internal.track.LaunchContext;
import cloud.aulasvirtuales.lms.scorm.internal.track.LaunchMode;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import cloud.aulasvirtuales.lms.scorm.internal.track.Thresholds;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.postgresql.util.PSQLException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Lanzar la actividad SCORM (spec §6) y la vista del estudiante ({@code /me}). El orden del lanzamiento:
 * <ol>
 *   <li>el personal ({@code course:update} o {@code assignment:grade}) juega en <b>vista previa</b> el paquete vigente {@code READY}: sin
 *       intentos, registros ni guardado;</li>
 *   <li>el estudiante (matrícula vigente; si no, 403) necesita el ítem vivo (404), el contenido configurado (409
 *       {@code SCORM_UNAVAILABLE}) y la actividad ya abierta (409 {@code SCORM_NOT_OPEN});</li>
 *   <li>un intento sin terminar se retoma: {@code NORMAL}, o {@code REVIEW} si la actividad cerró o el curso es de solo lectura
 *       (★ decisión 3). Si su paquete quedó {@code UNAVAILABLE} o {@code FAILED} y el vigente está {@code READY}, el intento pasa al vigente con sus
 *       registros por {@code identifier} (★ decisión 9);</li>
 *   <li>con el último terminado: {@code newAttempt} abre el siguiente con el vigente si quedan intentos (409
 *       {@code SCORM_NO_ATTEMPTS_LEFT}), la actividad está abierta y el curso admite escrituras; sin {@code newAttempt}, revisión del
 *       último (★ decisión 2);</li>
 *   <li>sin intentos, el primero con el vigente {@code READY} (409 {@code SCORM_NOT_READY}), si está abierta y es escribible.</li>
 * </ol>
 * Un lanzamiento normal o en revisión pone {@code last_launch_at} y suma al total la sesión pendiente de cada registro. Dos lanzamientos
 * a la vez chocan en el índice de «un intento sin terminar»: el segundo se repite en otra transacción y retoma el del primero.
 */
@Service
public class LaunchService {

    /**
     * Lo que abre el reproductor. {@code playerUrl}: la contenedora del Worker con el token del paquete del intento; {@code expiresAt}: la
     * caducidad del token; {@code startScoId}: el módulo con el último cambio de un intento sin terminar o, si no, el primero con inicio;
     * {@code scos}: por módulo {@code SCO}, su {@code seq}, el CMI de lanzamiento y su estado. Sin intento en la vista previa.
     */
    public record LaunchView(String mode, @JsonInclude(JsonInclude.Include.NON_NULL) UUID attemptId,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Integer attemptNumber, String version, String playerUrl,
                             String contentOrigin, Instant expiresAt, UUID startScoId, List<TocEntry> toc, Map<UUID, ScoState> scos) { }

    /** Un nodo del índice; {@code launchPath}: el inicio relativo al paquete ({@code href} con sus {@code parameters}), si lo tiene. */
    public record TocEntry(UUID id, UUID parentId, String title, ScoKind kind, int position,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String launchPath) { }

    /** Un módulo con seguimiento: {@code status} {@code NOT_STARTED}, {@code IN_PROGRESS}, {@code COMPLETED}, {@code PASSED} o {@code FAILED}. */
    public record ScoState(int seq, Map<String, String> cmi, String status) { }

    /**
     * La actividad para el estudiante. {@code attemptsAllowed} nulo = ilimitados; {@code canStartNew}: lanzar ahora crearía un intento;
     * {@code inProgress}: tiene uno sin terminar; {@code grade}: la nota entre intentos (si alguno tiene); {@code packageStatus}: el del
     * vigente (nulo sin paquete).
     */
    public record MeView(boolean available, Window window, Instant opensAt, Instant closesAt, Integer attemptsAllowed, int attemptsUsed,
                         boolean canStartNew, boolean inProgress, @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal grade,
                         BigDecimal maxPoints, String packageStatus, List<MyAttempt> attempts) { }

    /** Un intento propio; {@code grade}: la del intento, si tiene. */
    public record MyAttempt(int number, Instant startedAt, Instant lastActivityAt, boolean finished,
                            @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal grade) { }

    private static final String READY = "READY";

    private final ScormAccess access;
    private final Materials materials;
    private final ScormActivityStore activities;
    private final PackageStore packages;
    private final ScormAttemptStore attempts;
    private final TrackStore tracks;
    private final ScormGradeUpdates grades;
    private final ProgressRecorder progress;
    private final UserAccounts accounts;
    private final ApplicationEventPublisher events;
    private final ScormProperties props;
    private final TransactionTemplate tx;

    LaunchService(ScormAccess access, Materials materials, ScormActivityStore activities, PackageStore packages, ScormAttemptStore attempts,
                  TrackStore tracks, ScormGradeUpdates grades, ProgressRecorder progress, UserAccounts accounts,
                  ApplicationEventPublisher events, ScormProperties props, PlatformTransactionManager txManager) {
        this.access = access;
        this.materials = materials;
        this.activities = activities;
        this.packages = packages;
        this.attempts = attempts;
        this.tracks = tracks;
        this.grades = grades;
        this.progress = progress;
        this.accounts = accounts;
        this.events = events;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    // ------------------------------------------------------------------ el estudiante

    public MeView me(UUID courseId, UUID itemId) {
        return tx.execute(s -> {
            Ctx ctx = access.requireLearner(courseId);
            Instant now = now();
            materials.liveActivityItem(courseId, itemId, now, ItemKind.SCORM).orElseThrow(ScormInput::notFound);
            Config c = config(courseId, itemId);
            Window w = ScormRules.window(c.openAt(), c.closeAt(), now);
            List<AttemptTracks> mine = attempts.attemptsWithTracks(itemId, ctx.userId());
            boolean inProgress = mine.stream().anyMatch(a -> !a.finished());
            Optional<PackageRow> current = packages.current(itemId);
            boolean canStartNew = props.available() && !inProgress && w == Window.OPEN && !ctx.course().readOnly()
                    && ScormRules.canStartAnother(c.maxAttempts(), mine.size()) && current.filter(p -> READY.equals(p.status())).isPresent();
            List<MyAttempt> list = mine.stream().map(a -> new MyAttempt(a.number(), a.startedAt(), a.lastActivityAt(), a.finished(),
                    ScormScoring.attemptFraction(c.scoreMethod(), a.scos())
                            .map(f -> AttemptGrades.attemptGrade(f, BigDecimal.ONE, c.maxPoints())).orElse(null))).toList();
            BigDecimal grade = ScormScoring.grade(c.scoreMethod(), c.attemptMethod(), c.maxPoints(), mine).orElse(null);
            return new MeView(props.available(), w, c.openAt(), c.closeAt(), c.maxAttempts(), mine.size(), canStartNew, inProgress, grade,
                    c.maxPoints(), current.map(PackageRow::status).orElse(null), list);
        });
    }

    /** {@code newAttempt} del cuerpo del lanzamiento ({@code {newAttempt?: boolean}}; sin cuerpo, {@code false}); si no es booleano, 422. */
    public static boolean newAttempt(JsonNode body) {
        if (body == null || body.isNull()) return false;
        ScormInput in = new ScormInput(body);
        Boolean v = in.requireObject("body") ? in.bool("newAttempt") : null;
        in.throwIfInvalid();
        return Boolean.TRUE.equals(v);
    }

    /** Lanza la actividad para quien pregunta; {@code host}: el host real de la petición, del que sale el origen firmado. */
    public LaunchView launch(UUID courseId, UUID itemId, boolean newAttempt, String host) {
        String origin = AulaOrigin.of(host, props.aulaPort());
        try {
            return tx.execute(s -> launchOnce(courseId, itemId, newAttempt, origin));
        } catch (DuplicateKeyException e) {
            String constraint = constraint(e);
            if (!ScormAttemptStore.OPEN_UNIQUE.equals(constraint) && !ScormAttemptStore.NUMBER_UNIQUE.equals(constraint)) throw e;
            // Otro lanzamiento de la misma persona creó el intento a la vez. Fuera de la transacción revertida (tras el error la conexión no
            // admite más sentencias en ella) se relee en otra y se abre lo que creó el ganador, sin pedir otro intento nuevo: dos clics a la
            // vez en «Nuevo intento» crean uno solo.
            return tx.execute(s -> launchOnce(courseId, itemId, false, origin));
        }
    }

    /**
     * La restricción violada, leída del error de Postgres ({@link PSQLException#getServerErrorMessage()}); si el controlador no la trae,
     * la de los intentos que aparezca en el mensaje. {@code null} si no es ninguna conocida.
     */
    static String constraint(DuplicateKeyException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof PSQLException p && p.getServerErrorMessage() != null && p.getServerErrorMessage().getConstraint() != null) {
                return p.getServerErrorMessage().getConstraint();
            }
        }
        String msg = String.valueOf(e.getMessage());
        if (msg.contains(ScormAttemptStore.OPEN_UNIQUE)) return ScormAttemptStore.OPEN_UNIQUE;
        if (msg.contains(ScormAttemptStore.NUMBER_UNIQUE)) return ScormAttemptStore.NUMBER_UNIQUE;
        return null;
    }

    private LaunchView launchOnce(UUID courseId, UUID itemId, boolean newAttempt, String origin) {
        Optional<ScormAccess.Staff> staff = access.staff(courseId);
        if (staff.isPresent()) return preview(staff.get(), itemId, origin);
        Ctx ctx = access.requireLearner(courseId);
        Instant now = now();
        materials.liveActivityItem(courseId, itemId, now, ItemKind.SCORM).orElseThrow(ScormInput::notFound);
        Config c = config(courseId, itemId);
        if (!props.available()) throw new DomainException(ErrorCode.SCORM_UNAVAILABLE);
        Window w = ScormRules.window(c.openAt(), c.closeAt(), now);
        if (w == Window.NOT_OPEN) throw new DomainException(ErrorCode.SCORM_NOT_OPEN);
        UUID me = ctx.userId();

        AttemptRow a;
        LaunchMode mode;
        Optional<AttemptRow> open = attempts.unfinishedForUpdate(itemId, me);
        if (open.isPresent()) {
            a = followReupload(c, open.get(), now);
            mode = w == Window.OPEN && !ctx.course().readOnly() ? LaunchMode.NORMAL : LaunchMode.REVIEW;
        } else {
            List<AttemptRow> mine = attempts.attemptsOf(itemId, me);
            if (!mine.isEmpty() && !newAttempt) {
                a = mine.getLast();
                mode = LaunchMode.REVIEW;
            } else {
                if (!ScormRules.canStartAnother(c.maxAttempts(), mine.size())) throw new DomainException(ErrorCode.SCORM_NO_ATTEMPTS_LEFT);
                if (w == Window.CLOSED) throw new DomainException(ErrorCode.SCORM_NOT_OPEN);
                ctx.course().requireWritable();
                a = create(c, me, now);
                mode = LaunchMode.NORMAL;
            }
        }
        PackageRow p = packages.find(a.packageId()).filter(x -> READY.equals(x.status()))
                .orElseThrow(() -> new DomainException(ErrorCode.SCORM_NOT_READY));
        attempts.launched(a.id(), now);
        tracks.foldPendingSessions(a.id());
        return view(p, a, mode, me, tracks.ofAttempt(a.id()), now, origin);
    }

    /** La vista previa del personal: el vigente {@code READY}, sin escribir nada. El ítem puede estar en borrador. */
    private LaunchView preview(ScormAccess.Staff staff, UUID itemId, String origin) {
        UUID courseId = staff.course().id();
        materials.activityItem(courseId, itemId, ItemKind.SCORM).orElseThrow(ScormInput::notFound);
        config(courseId, itemId);
        if (!props.available()) throw new DomainException(ErrorCode.SCORM_UNAVAILABLE);
        PackageRow p = packages.current(itemId).filter(x -> READY.equals(x.status()))
                .orElseThrow(() -> new DomainException(ErrorCode.SCORM_NOT_READY));
        return view(p, null, LaunchMode.PREVIEW, staff.userId(), Map.of(), now(), origin);
    }

    /**
     * Intento nuevo con el paquete vigente {@code READY}. Con {@code FIRST_LAUNCH} el ítem queda hecho. Un paquete sin módulos con
     * seguimiento deja el intento terminado al crearlo: publica {@link ScormAttemptFinished}, con {@code ALL_SCOS} marca el ítem y, si la
     * nota cambió, {@code ScormGradeChanged}.
     */
    private AttemptRow create(Config c, UUID me, Instant now) {
        PackageRow current = packages.current(c.itemId()).filter(x -> READY.equals(x.status()))
                .orElseThrow(() -> new DomainException(ErrorCode.SCORM_NOT_READY));
        boolean noScos = packages.scos(current.id()).stream().noneMatch(s -> s.kind() == ScoKind.SCO);
        Optional<BigDecimal> before = noScos ? grades.current(c, me) : Optional.empty();
        AttemptRow a = attempts.insert(c.itemId(), me, attempts.nextNumber(c.itemId(), me), current.id(), noScos, now);
        if (c.completion() == CompletionRule.FIRST_LAUNCH) progress.activityParticipated(me, c.courseId(), c.itemId());
        if (noScos) {
            events.publishEvent(new ScormAttemptFinished(c.courseId(), c.itemId(), me, a.id(), now));
            if (c.completion() == CompletionRule.ALL_SCOS) progress.activityParticipated(me, c.courseId(), c.itemId());
            grades.publishIfChanged(c, me, before, now);
        }
        return a;
    }

    /**
     * ★ Decisión 9: un intento sin terminar cuyo paquete ya no se puede usar ({@code UNAVAILABLE}: restaurado sin archivos; o
     * {@code FAILED}: el reproceso tras restaurar falló por el almacén o la cuota) pasa al vigente si está {@code READY}, con sus registros
     * por {@code identifier}; los que no casan se descartan (y la nota puede cambiar). Uno {@code PROCESSING} espera a quedar listo.
     */
    private AttemptRow followReupload(Config c, AttemptRow a, Instant now) {
        boolean unusable = packages.find(a.packageId()).filter(p -> "UNAVAILABLE".equals(p.status()) || "FAILED".equals(p.status())).isPresent();
        if (!unusable) return a;
        Optional<PackageRow> current = packages.current(a.itemId()).filter(p -> READY.equals(p.status()) && !p.id().equals(a.packageId()));
        if (current.isEmpty()) return a;
        Optional<BigDecimal> before = grades.current(c, a.userId());
        tracks.moveTo(a.id(), current.get().id());
        attempts.movePackage(a.id(), current.get().id());
        grades.publishIfChanged(c, a.userId(), before, now);
        return attempts.find(a.id()).orElseThrow();
    }

    // ------------------------------------------------------------------ la vista

    private LaunchView view(PackageRow p, AttemptRow a, LaunchMode mode, UUID userId, Map<UUID, TrackRow> byScoId, Instant now, String origin) {
        List<ScoRow> nodes = packages.scos(p.id());
        String name = learnerName(userId);
        Map<UUID, ScoState> scos = new LinkedHashMap<>();
        for (ScoRow node : nodes) {
            if (node.kind() != ScoKind.SCO) continue;
            TrackRow t = byScoId.get(node.id());
            scos.put(node.id(), new ScoState(t == null ? 0 : t.seq(), launchCmi(p, node, t, userId, name, mode), status(t)));
        }
        UUID start = null;
        if (a != null && !a.finished()) {
            start = byScoId.values().stream().filter(t -> scos.containsKey(t.scoId())).max(Comparator.comparing(TrackRow::updatedAt))
                    .map(TrackRow::scoId).orElse(null);
        }
        if (start == null) start = nodes.stream().filter(n -> n.href() != null).map(ScoRow::id).findFirst().orElse(null);
        List<TocEntry> toc = nodes.stream().map(n -> new TocEntry(n.id(), n.parentId(), n.title(), n.kind(), n.position(),
                n.href() == null ? null : LaunchPaths.join(n.href(), n.parameters()))).toList();
        long exp = now.plus(props.tokenTtl()).getEpochSecond();
        String token = ContentTokens.sign(props.signingKey(), TenantContext.require(), p.id(), userId, origin, exp);
        return new LaunchView(mode.name(), a == null ? null : a.id(), a == null ? null : a.number(), p.version().code(),
                props.contentBaseUrl() + "/player/" + token, props.contentOrigin(), Instant.ofEpochSecond(exp), start, toc, scos);
    }

    /** El CMI con el que se lanza el módulo: lo guardado más lo que gestiona la plataforma ({@link CmiNormalizer#launchCmi}). */
    Map<String, String> launchCmi(PackageRow p, ScoRow node, TrackRow t, UUID userId, String name, LaunchMode mode) {
        Thresholds th = new Thresholds(node.masteryScore(), node.completionThreshold(), node.scaledPassingScore());
        return CmiNormalizer.launchCmi(p.version(), t == null ? Map.of() : t.cmi(), th,
                new LaunchContext(userId.toString(), name, mode, t == null ? 0 : t.totalSeconds(), node.launchData()));
    }

    /** El nombre que ve el paquete ({@code cmi.core.student_name} / {@code cmi.learner_name}). */
    String learnerName(UUID userId) {
        return accounts.findById(userId).map(UserAccount::displayName).orElse(null);
    }

    private static String status(TrackRow t) {
        return t == null ? "NOT_STARTED" : status(t.completion(), t.success());
    }

    /** El estado de un módulo con registro: {@code PASSED}/{@code FAILED} si el éxito se conoce; si no, {@code COMPLETED} o {@code IN_PROGRESS}. */
    static String status(String completion, String success) {
        if ("PASSED".equals(success) || "FAILED".equals(success)) return success;
        return "COMPLETED".equals(completion) ? "COMPLETED" : "IN_PROGRESS";
    }

    private Config config(UUID courseId, UUID itemId) {
        return activities.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(ScormInput::notFound);
    }

    static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MICROS); }
}
