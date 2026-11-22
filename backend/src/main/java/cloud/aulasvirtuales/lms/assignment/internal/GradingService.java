package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.AssignmentGraded;
import cloud.aulasvirtuales.lms.assignment.AssignmentReturned;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.FileDownload;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionDetail;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionPage;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionRow;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionView;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: GradingService
 *
 * Panel de entregas y calificación (solo quien edita el curso). Calificar y devolver toman los bloqueos en el mismo orden que
 * la entrega (ítem KEY SHARE → tarea SHARE → fila de la entrega): la comparación con {@code max_points} se hace contra la
 * configuración bloqueada, así una edición simultánea que baje el máximo (409 si hay notas mayores) no puede cruzarse con una
 * nota recién puesta.
 */
@Service
public class GradingService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 100;
    static final int MAX_FEEDBACK = 10_000;
    private static final int ACCOUNT_BATCH = 500;

    private final AssignmentAccess access;
    private final AssignmentStore configs;
    private final SubmissionStore submissions;
    private final AssignmentViews views;
    private final CourseGroups groups;
    private final UserAccounts accounts;
    private final Assets assets;
    private final AssignmentNotifier notifier;
    private final ApplicationEventPublisher events;
    private final AssignmentClock clock;
    private final Messages messages;

    GradingService(AssignmentAccess access, AssignmentStore configs, SubmissionStore submissions, AssignmentViews views,
                   CourseGroups groups, UserAccounts accounts, Assets assets, AssignmentNotifier notifier,
                   ApplicationEventPublisher events, AssignmentClock clock, Messages messages) {
        this.access = access;
        this.configs = configs;
        this.submissions = submissions;
        this.views = views;
        this.groups = groups;
        this.accounts = accounts;
        this.assets = assets;
        this.notifier = notifier;
        this.events = events;
        this.clock = clock;
        this.messages = messages;
    }

    private record Student(UUID id, String name, String key) { }

    /**
     * Function: list
     *
     * Página del panel: los estudiantes matriculados (nunca docentes) con el estado de su entrega, ordenados por (nombre sin
     * acentos ni mayúsculas, id). Solo los que quien califica puede ver ({@code group}: ausente = todos, {@code none} = sin
     * paralelo, o un paralelo); el conjunto visible se pide una vez. {@code status}: NOT_SUBMITTED, SUBMITTED, LATE, GRADED o {@code pending} (entregadas sin
     * calificar). Estado o cursor inválidos ⇒ 422.
     */
    @Transactional(readOnly = true)
    public SubmissionPage list(UUID courseId, UUID itemId, String status, String group, String cursor, Integer limit) {
        AssignmentAccess.Ctx ctx = access.requireGrade(courseId, itemId);
        UUID wanted = CourseGroups.parseGroup(group);
        Filter filter = Filter.parse(status);
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        int size = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);

        Map<UUID, SubmissionStore.Summary> byUser = new HashMap<>();
        for (SubmissionStore.Summary s : submissions.summaries(itemId)) byUser.put(s.userId(), s);
        List<SubmissionRow> rows = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (Student s : roster(courseId, groups.visibleStudentIds(ctx.userId(), courseId, wanted))) {
            SubmissionStore.Summary sub = byUser.get(s.id());
            String st = statusOf(sub);
            if (!filter.matches(st)) continue;
            if (after != null && compare(s, after) <= 0) continue;
            rows.add(new SubmissionRow(s.id(), s.name(), st, sub == null ? null : sub.submittedAt(), sub == null ? null : sub.points()));
            keys.add(s.key());
            if (rows.size() > size) break;
        }
        boolean more = rows.size() > size;
        List<SubmissionRow> page = more ? rows.subList(0, size) : rows;
        String next = more ? new Cursor(keys.get(size - 1), page.get(size - 1).userId()).encode() : null;
        return new SubmissionPage(List.copyOf(page), next);
    }

    /** Entrega de un estudiante con enlaces de descarga de SUS archivos; sin entrega ⇒ 404. */
    @Transactional(readOnly = true)
    public SubmissionDetail detail(UUID courseId, UUID itemId, UUID userId) {
        AssignmentAccess.Ctx ctx = access.requireGrade(courseId, itemId);
        requireVisible(ctx, courseId, userId);
        configs.findByItem(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(GradingService::notFound);
        SubmissionStore.Row row = submissions.find(itemId, userId).orElseThrow(GradingService::notFound);
        List<UUID> ids = submissions.fileIds(row.id());          // solo los archivos de ESTA entrega
        Map<UUID, AssetView> found = assets.findAll(ids);
        List<FileDownload> files = ids.stream().map(found::get).filter(a -> a != null)
                .map(a -> new FileDownload(a.id(), a.originalFilename(), a.sizeBytes(), assets.downloadUrl(a.id(), false))).toList();
        return new SubmissionDetail(views.of(row), displayName(userId), files);
    }

    /**
     * Function: grade
     *
     * Califica (o recalifica) la entrega. 404 si el estudiante no entregó; 422 si la nota está fuera de {@code [0, maxPoints]},
     * tiene más de dos decimales o el comentario pasa de {@value #MAX_FEEDBACK} caracteres. Avisa al estudiante solo si la nota
     * cambió; publica {@link AssignmentGraded}.
     */
    @Transactional
    public SubmissionView grade(UUID courseId, UUID itemId, UUID userId, BigDecimal points, String feedback) {
        AssignmentAccess.Ctx ctx = access.requireGrade(courseId, itemId);
        ctx.course().requireWritable();
        if (userId == null) throw notFound();
        requireVisible(ctx, courseId, userId);
        if (!configs.lockItemKeyShare(itemId)) throw notFound();
        Config c = configs.findByItemForShare(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(GradingService::notFound);
        SubmissionStore.Row current = submissions.findForUpdate(itemId, userId).orElseThrow(GradingService::notFound);
        BigDecimal p = requirePoints(points, c.maxPoints());
        String note = cleanFeedback(feedback);

        Instant now = clock.now().truncatedTo(ChronoUnit.MICROS);
        submissions.grade(current.id(), p, note, ctx.userId(), now);
        boolean changed = current.points() == null || current.points().compareTo(p) != 0;
        if (changed) notifier.graded(courseId, itemId, ctx.item().title(), userId, ctx.userId(), p, c.maxPoints());
        events.publishEvent(new AssignmentGraded(courseId, itemId, userId, p, ctx.userId(), now));
        return views.of(submissions.find(itemId, userId).orElseThrow());
    }

    /**
     * Function: returnSubmission
     *
     * Devuelve la entrega: quita nota, comentario y calificador para que el estudiante pueda reemplazarla. Idempotente; no avisa.
     * Publica {@link AssignmentReturned} solo si había nota que quitar.
     */
    @Transactional
    public SubmissionView returnSubmission(UUID courseId, UUID itemId, UUID userId) {
        AssignmentAccess.Ctx ctx = access.requireGrade(courseId, itemId);
        ctx.course().requireWritable();
        if (userId == null) throw notFound();
        requireVisible(ctx, courseId, userId);
        if (!configs.lockItemKeyShare(itemId)) throw notFound();
        configs.findByItemForShare(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(GradingService::notFound);
        SubmissionStore.Row current = submissions.findForUpdate(itemId, userId).orElseThrow(GradingService::notFound);
        if (current.gradedAt() != null) {
            submissions.clearGrade(current.id());
            events.publishEvent(new AssignmentReturned(courseId, itemId, userId, clock.now()));
        }
        return views.of(submissions.find(itemId, userId).orElseThrow());
    }

    // ---- ayudas

    /** 404 (el mismo que «no hay entrega») si quien califica no puede ver a esa persona; la regla vive en {@link CourseGroups}. */
    private void requireVisible(AssignmentAccess.Ctx ctx, UUID courseId, UUID userId) {
        if (!groups.canSeePerson(ctx.userId(), courseId, userId)) throw notFound();
    }

    private static BigDecimal requirePoints(BigDecimal v, BigDecimal max) {
        if (v == null || v.signum() < 0 || v.compareTo(max) > 0 || v.stripTrailingZeros().scale() > 2) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        return v;
    }

    private static String cleanFeedback(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.isEmpty()) return null;
        if (s.length() > MAX_FEEDBACK) throw new DomainException(ErrorCode.VALIDATION);
        return s;
    }

    private static String statusOf(SubmissionStore.Summary s) {
        if (s == null) return "NOT_SUBMITTED";
        if (s.gradedAt() != null) return "GRADED";
        return s.late() ? "LATE" : "SUBMITTED";
    }

    /** Filtro del listado: sin valor = todos; {@code pending} = SUBMITTED o LATE; si no, un estado exacto. */
    private record Filter(java.util.Set<String> accepted) {
        private static final java.util.Set<String> STATES = java.util.Set.of("NOT_SUBMITTED", "SUBMITTED", "LATE", "GRADED");

        static Filter parse(String raw) {
            if (raw == null || raw.isBlank()) return new Filter(null);
            String v = raw.strip().toUpperCase(Locale.ROOT);
            if (v.equals("PENDING")) return new Filter(java.util.Set.of("SUBMITTED", "LATE"));
            if (!STATES.contains(v)) throw new DomainException(ErrorCode.VALIDATION);
            return new Filter(java.util.Set.of(v));
        }

        boolean matches(String status) { return accepted == null || accepted.contains(status); }
    }

    private List<Student> roster(UUID courseId, List<UUID> ids) {
        Map<UUID, UserAccount> byId = new HashMap<>();
        for (int i = 0; i < ids.size(); i += ACCOUNT_BATCH) {
            for (UserAccount a : accounts.findAllById(ids.subList(i, Math.min(ids.size(), i + ACCOUNT_BATCH)))) byId.put(a.id(), a);
        }
        String deleted = messages.get("assignment.grading.deleted-user");
        List<Student> out = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            UserAccount a = byId.get(id);
            String name = a == null || a.displayName() == null || a.displayName().isBlank() ? deleted : a.displayName();
            out.add(new Student(id, name, nameKey(name)));
        }
        out.sort(Comparator.comparing(Student::key).thenComparing(s -> s.id().toString()));
        return out;
    }

    private String displayName(UUID userId) {
        return accounts.findById(userId).map(UserAccount::displayName).filter(n -> n != null && !n.isBlank())
                .orElseGet(() -> messages.get("assignment.grading.deleted-user"));
    }

    private static int compare(Student s, Cursor c) {
        int cmp = s.key().compareTo(c.nameKey());
        return cmp != 0 ? cmp : s.id().toString().compareTo(c.id().toString());
    }

    /** Sin acentos ni mayúsculas, espacios colapsados y acotado: el orden alfabético que ve el docente. */
    static String nameKey(String name) {
        String flat = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ").strip();
        return flat.length() <= Cursor.MAX_KEY ? flat : flat.substring(0, Cursor.MAX_KEY);
    }

    /** Cursor opaco (base64url) de la posición en el listado: {@code nameKey|id}; cualquier otra entrada ⇒ 422. */
    record Cursor(String nameKey, UUID id) {

        static final int MAX_KEY = 1000;

        String encode() {
            String key = Base64.getUrlEncoder().withoutPadding().encodeToString(nameKey.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(("G|" + key + "|" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String raw) {
            try {
                String[] p = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
                if (p.length != 3 || !"G".equals(p[0])) throw new IllegalArgumentException();
                String key = new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8);
                if (key.length() > MAX_KEY) throw new IllegalArgumentException();
                return new Cursor(key, UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw new DomainException(ErrorCode.VALIDATION);
            }
        }
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
