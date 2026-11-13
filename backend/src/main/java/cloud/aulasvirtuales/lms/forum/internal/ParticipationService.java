package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.csv.CsvWriter;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Informe de participación de una actividad del foro (spec §5): TODOS los estudiantes con matrícula vigente (rol de arquetipo
 * estudiante, también los de participación cero), con temas, respuestas, primera y última participación, mensajes tardíos y
 * respuestas aceptadas. Es una superficie del docente: {@code forum:moderate} o {@code course:update}, y no aplica
 * {@link RespondFirstFilter}. La lista de estudiantes y sus nombres vienen de los módulos de matrícula e identidad (en lotes);
 * los números, de UNA consulta agrupada ({@link ParticipationStore}). Orden y paginación por keyset
 * {@code (nombre normalizado, id)}, estables con nombres repetidos.
 */
@Service
public class ParticipationService {

    /** Tope de filas de la exportación CSV; más ⇒ 422 {@code FORUM_REPORT_TOO_LARGE}. */
    public static final int MAX_CSV_ROWS = 20_000;

    /** Ids por lote al leer las cuentas (acota los parámetros de cada consulta). */
    private static final int ACCOUNT_BATCH = 1000;

    private static final int MAX_SLUG = 40;

    /**
     * Una fila del informe. {@code late} es el NÚMERO de mensajes del estudiante creados después de {@code due_at} (0 sin plazo);
     * {@code name} es el nombre visible, o «Usuario eliminado» localizado si la cuenta ya no existe; {@code username} nulo en ese caso.
     */
    public record Row(UUID userId, String name, String username, int topics, int replies, Instant firstAt, Instant lastAt, int late,
                      int acceptedAnswers) { }

    public record Page(List<Row> items, String nextCursor) { }

    /** El CSV listo para enviar: nombre de archivo ya saneado y bytes (UTF-8 con BOM). */
    public record CsvExport(String filename, byte[] content) { }

    private record Student(UUID id, String name, String username, String key) { }

    private final ForumAccess access;
    private final ActivityStore activities;
    private final ParticipationStore store;
    private final CourseGroups groups;
    private final UserAccounts accounts;
    private final Materials materials;
    private final ForumProperties props;
    private final Messages messages;

    ParticipationService(ForumAccess access, ActivityStore activities, ParticipationStore store, CourseGroups groups, UserAccounts accounts,
                         Materials materials, ForumProperties props, Messages messages) {
        this.access = access;
        this.activities = activities;
        this.store = store;
        this.groups = groups;
        this.accounts = accounts;
        this.materials = materials;
        this.props = props;
        this.messages = messages;
    }

    /**
     * Una página del informe; {@code group} (vacío = todos, {@code none} = sin paralelo, o el id de un paralelo) acota la lista a los
     * estudiantes que quien mira puede ver. Cursor manipulado ⇒ 422, espacio de otro curso o que no es una actividad ⇒ 404, sin permiso ⇒ 403. */
    @Transactional(readOnly = true)
    public Page page(UUID courseId, UUID spaceId, String group, String cursor, Integer limit) {
        ActivityStore.Row activity = requireReport(courseId, spaceId);
        UUID wanted = CourseGroups.parseGroup(group);
        ForumCursor.Participation after = cursor == null ? null : ForumCursor.Participation.decode(cursor);
        int size = limit == null ? props.defaultPageSize() : Math.clamp(limit, 1, props.maxPageSize());
        List<Student> roster = roster(visible(courseId, wanted));
        int from = after == null ? 0 : firstAfter(roster, after);
        List<Student> window = roster.subList(from, Math.min(roster.size(), from + size));
        Map<UUID, ParticipationStore.Stats> stats = store.byAuthor(activity.spaceId(), window.stream().map(Student::id).toList());
        List<Row> items = window.stream().map(s -> row(s, stats.getOrDefault(s.id(), ParticipationStore.Stats.NONE))).toList();
        String next = from + size < roster.size() ? cursorOf(window.getLast()).encode() : null;
        return new Page(items, next);
    }

    /** El informe completo en CSV, con las mismas filas que {@link #page} para el mismo {@code group}; más de {@value #MAX_CSV_ROWS} estudiantes ⇒ 422 {@code FORUM_REPORT_TOO_LARGE}. */
    @Transactional(readOnly = true)
    public CsvExport csv(UUID courseId, UUID spaceId, String group) {
        ActivityStore.Row activity = requireReport(courseId, spaceId);
        List<UUID> ids = visible(courseId, CourseGroups.parseGroup(group));
        if (ids.size() > MAX_CSV_ROWS) throw new DomainException(ErrorCode.FORUM_REPORT_TOO_LARGE, MAX_CSV_ROWS);
        List<Student> roster = roster(ids);
        Map<UUID, ParticipationStore.Stats> stats = store.byAuthor(activity.spaceId(), null);
        CsvWriter csv = new CsvWriter().row(List.of(
                messages.get("forum.participation.csv.name"), messages.get("forum.participation.csv.username"),
                messages.get("forum.participation.csv.topics"), messages.get("forum.participation.csv.replies"),
                messages.get("forum.participation.csv.first-at"), messages.get("forum.participation.csv.last-at"),
                messages.get("forum.participation.csv.late"), messages.get("forum.participation.csv.accepted")));
        for (Student s : roster) {
            Row r = row(s, stats.getOrDefault(s.id(), ParticipationStore.Stats.NONE));
            csv.row(List.of(r.name(), r.username() == null ? "" : r.username(), String.valueOf(r.topics()), String.valueOf(r.replies()),
                    r.firstAt() == null ? "" : r.firstAt().toString(), r.lastAt() == null ? "" : r.lastAt().toString(),
                    String.valueOf(r.late()), String.valueOf(r.acceptedAnswers())));
        }
        String title = materials.activityItem(courseId, activity.itemId()).map(ActivityItemView::title).orElse("");
        return new CsvExport("participacion-" + slug(title) + ".csv", csv.toBytes());
    }

    /**
     * Acceso al informe: el espacio debe ser una actividad de ESE curso (otro curso o el muro ⇒ 404, vía {@link ForumAccess}) y
     * quien pregunta modera el foro o edita el curso (si no, 403).
     */
    private ActivityStore.Row requireReport(UUID courseId, UUID spaceId) {
        ForumAccess.Ctx ctx = access.requireView(courseId, spaceId);
        ActivityStore.Row activity = activities.findBySpace(ctx.space().id())
                .filter(a -> a.courseId().equals(courseId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!ctx.canModerate() && !materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        return activity;
    }

    /** Estudiantes que quien mira puede ver (la regla vive en {@link CourseGroups}); se resuelve una vez por petición. */
    private List<UUID> visible(UUID courseId, UUID group) {
        return groups.visibleStudentIds(AuthenticatedPrincipal.current().userId(), courseId, group);
    }

    /** Estudiantes ordenados por (nombre normalizado, id). Una cuenta que ya no existe se muestra como «Usuario eliminado». */
    private List<Student> roster(List<UUID> ids) {
        Map<UUID, UserAccount> byId = new HashMap<>();
        for (int i = 0; i < ids.size(); i += ACCOUNT_BATCH) {
            for (UserAccount a : accounts.findAllById(ids.subList(i, Math.min(ids.size(), i + ACCOUNT_BATCH)))) byId.put(a.id(), a);
        }
        String deleted = messages.get("forum.participation.deleted-user");
        List<Student> out = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            UserAccount a = byId.get(id);
            String name = a == null || a.displayName() == null || a.displayName().isBlank() ? deleted : a.displayName();
            out.add(new Student(id, name, a == null ? null : a.username(), nameKey(name)));
        }
        out.sort(ORDER);
        return out;
    }

    /** Orden total: nombre normalizado y, a igual nombre, id (comparado como texto: el orden de {@code UUID} firma los bytes). */
    private static final Comparator<Student> ORDER = Comparator.comparing(Student::key).thenComparing(s -> s.id().toString());

    private static int firstAfter(List<Student> roster, ForumCursor.Participation after) {
        int lo = 0;
        int hi = roster.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            Student s = roster.get(mid);
            int cmp = s.key().compareTo(after.nameKey());
            if (cmp == 0) cmp = s.id().toString().compareTo(after.id().toString());
            if (cmp <= 0) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    private static ForumCursor.Participation cursorOf(Student s) { return new ForumCursor.Participation(s.key(), s.id()); }

    private static Row row(Student s, ParticipationStore.Stats st) {
        return new Row(s.id(), s.name(), s.username(), st.topics(), st.replies(), st.firstAt(), st.lastAt(), st.late(), st.acceptedAnswers());
    }

    /** Clave de orden: sin tildes, en minúsculas, espacios colapsados y acotada (cabe en el cursor). */
    static String nameKey(String name) {
        String flat = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ").strip();
        return flat.length() <= ForumCursor.Participation.MAX_NAME_KEY ? flat : flat.substring(0, ForumCursor.Participation.MAX_NAME_KEY);
    }

    /** Fragmento de nombre de archivo: solo {@code [a-z0-9-]}, sin guiones en los extremos ni repetidos, de longitud acotada. */
    static String slug(String title) {
        String s = Normalizer.normalize(title == null ? "" : title, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        if (s.length() > MAX_SLUG) s = s.substring(0, MAX_SLUG);
        s = s.replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "actividad" : s;
    }
}
