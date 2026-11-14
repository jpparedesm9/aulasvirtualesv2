package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAccess.Ctx;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.Config;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAttemptStore.ScoDetail;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * El informe del personal de una actividad SCORM (spec §8; {@code assignment:grade}, por paralelo): la tabla de personas, el detalle de
 * una persona por intento y módulo, y borrar los intentos de una persona ({@code course:update}). Solo estudiantes que quien mira ve
 * ({@link ScormAccess#visibleStudentIds}): una persona de otro paralelo, sin matrícula vigente o de otro curso responde 404, como si no
 * existiera. La nota sale de la misma lectura que {@code /me} y el calificador ({@link ScormAttemptStore#attemptsWithTracks} y
 * {@link ScormScoring#grade}); se calcula al pedirla.
 */
@Service
public class ScormReportService {

    private static final Logger log = LoggerFactory.getLogger(ScormReportService.class);

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 100;
    private static final int ACCOUNT_BATCH = 500;
    static final String NOT_STARTED = "NOT_STARTED";
    static final String IN_PROGRESS = "IN_PROGRESS";
    static final String FINISHED = "FINISHED";
    private static final List<String> STATES = List.of(NOT_STARTED, IN_PROGRESS, FINISHED);

    /**
     * Una fila de la tabla. {@code state}: {@code FINISHED} si algún intento terminó, {@code IN_PROGRESS} si tiene alguno sin terminar,
     * {@code NOT_STARTED} si no tiene intentos; {@code grade}: la nota de la actividad (nula sin nota); {@code totalSeconds}: el tiempo de
     * todos sus intentos, con la sesión pendiente; {@code lastActivityAt}: nula sin intentos.
     */
    public record PersonRow(UUID userId, String name, String email, List<String> groups, String state, int attempts, BigDecimal grade,
                            long totalSeconds, Instant lastActivityAt) { }

    /** Una página de la tabla; {@code nextCursor} nulo: no hay más. */
    public record PersonPage(List<PersonRow> items, String nextCursor) { }

    /** Un módulo de un intento: {@code status} como en el lanzamiento; {@code score} de 0 a 1 (nulo si no informó). */
    public record ScoView(String title, String status, BigDecimal score, long totalSeconds) { }

    /** Un intento de la persona; {@code grade}: la del intento (nula sin nota); {@code packageVersion}: {@code 1.2} o {@code 2004}. */
    public record AttemptView(int number, String packageVersion, Instant startedAt, Instant lastActivityAt, boolean finished, BigDecimal grade,
                              List<ScoView> scos) { }

    /** El detalle de una persona. */
    public record PersonDetail(List<AttemptView> attempts) { }

    /** Quién es y su fila, con la clave de orden por nombre. */
    record Entry(String key, PersonRow row) { }

    /** Las personas que ve quien pregunta, por (nombre, persona). */
    record Roster(Config config, List<Entry> people) { }

    private final ScormAccess access;
    private final ScormActivityStore activities;
    private final ScormAttemptStore attempts;
    private final ScormGradeUpdates grades;
    private final UserAccounts accounts;
    private final Messages messages;

    ScormReportService(ScormAccess access, ScormActivityStore activities, ScormAttemptStore attempts, ScormGradeUpdates grades,
                       UserAccounts accounts, Messages messages) {
        this.access = access;
        this.activities = activities;
        this.attempts = attempts;
        this.grades = grades;
        this.accounts = accounts;
        this.messages = messages;
    }

    // ------------------------------------------------------------------ lecturas

    /**
     * La tabla de personas. {@code group}: ausente, {@code none} o un paralelo; {@code state}: {@code NOT_STARTED}, {@code IN_PROGRESS} o
     * {@code FINISHED}; {@code cursor}: el {@code nextCursor} de la página anterior. Un estado o cursor inválidos ⇒ 422.
     */
    @Transactional(readOnly = true)
    public PersonPage people(UUID courseId, UUID itemId, String group, String state, String cursor, Integer limit) {
        Ctx ctx = access.requireGrade(courseId);
        UUID wanted = CourseGroups.parseGroup(group);
        boolean filtered = state != null && !state.isBlank();
        if (filtered && !STATES.contains(state)) throw ScormInput.invalid(List.of(new ScormInput.FieldError("state", "invalid")));
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        int size = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);
        List<PersonRow> rows = new ArrayList<>();
        Cursor last = null;
        boolean more = false;
        for (Entry e : roster(ctx, itemId, wanted).people()) {
            if (filtered && !state.equals(e.row().state())) continue;
            Cursor here = new Cursor(e.key(), e.row().userId());
            if (after != null && here.compareTo(after) <= 0) continue;
            if (rows.size() == size) {
                more = true;
                break;
            }
            rows.add(e.row());
            last = here;
        }
        return new PersonPage(List.copyOf(rows), more ? last.encode() : null);
    }

    /** Los intentos de una persona que quien pregunta ve, cada uno con sus módulos; si no la ve, 404. */
    @Transactional(readOnly = true)
    public PersonDetail person(UUID courseId, UUID itemId, UUID userId) {
        Ctx ctx = access.requireGrade(courseId);
        Config c = config(courseId, itemId);
        requireVisible(ctx, courseId, userId);
        List<AttemptTracks> mine = attempts.attemptsWithTracks(itemId, userId);
        Map<UUID, List<ScoDetail>> scos = attempts.scoDetails(itemId, userId);
        Map<UUID, String> versions = attempts.versionsOf(itemId, userId);
        List<AttemptView> out = new ArrayList<>();
        for (AttemptTracks a : mine) {
            BigDecimal grade = ScormScoring.attemptFraction(c.scoreMethod(), a.scos())
                    .map(f -> AttemptGrades.attemptGrade(f, BigDecimal.ONE, c.maxPoints())).orElse(null);
            List<ScoView> views = scos.getOrDefault(a.id(), List.of()).stream().map(ScormReportService::sco).toList();
            out.add(new AttemptView(a.number(), versions.get(a.id()), a.startedAt(), a.lastActivityAt(), a.finished(), grade, views));
        }
        return new PersonDetail(out);
    }

    private static ScoView sco(ScoDetail d) {
        String status = d.completion() == null ? "NOT_STARTED" : LaunchService.status(d.completion(), d.success());
        return new ScoView(d.title(), status, d.score(), d.totalSeconds());
    }

    // ------------------------------------------------------------------ borrar

    /**
     * Borra todos los intentos de la persona (y sus registros); {@code course:update}, curso escribible y persona visible (si no, 404).
     * Si la nota cambió, publica {@code ScormGradeChanged} en la misma transacción. El completado del ítem no se deshace. Deja una línea
     * {@code INFO} solo con ids. Devuelve cuántos intentos borró.
     */
    @Transactional
    public int deleteAttempts(UUID courseId, UUID itemId, UUID userId) {
        Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        Config c = config(courseId, itemId);
        requireVisible(ctx, courseId, userId);
        Optional<BigDecimal> before = grades.current(c, userId);
        int deleted = attempts.deleteOfUser(itemId, userId);
        if (deleted > 0) grades.publishIfChanged(c, userId, before, Instant.now());
        log.info("Intentos SCORM borrados: por={} curso={} item={} persona={} cantidad={}", ctx.userId(), courseId, itemId, userId, deleted);
        return deleted;
    }

    // ------------------------------------------------------------------ para el CSV

    /** Todas las personas que ve quien pregunta ({@code group}: como {@link CourseGroups#parseGroup}), por nombre. */
    Roster roster(Ctx ctx, UUID itemId, UUID group) {
        UUID courseId = ctx.course().id();
        Config c = config(courseId, itemId);
        List<UUID> ids = access.visibleStudentIds(ctx.userId(), courseId, group);
        Map<UUID, UserAccount> byId = accountsOf(ids);
        Map<UUID, List<GroupRef>> groups = ids.isEmpty() ? Map.of() : access.groupsByUser(courseId, ids);
        Map<UUID, List<AttemptTracks>> tracks = attempts.attemptsWithTracks(itemId, ids);
        Map<UUID, Long> seconds = attempts.secondsByUser(itemId, ids);
        String deleted = messages.get("scorm.results.deleted-user");
        List<Entry> people = new ArrayList<>();
        for (UUID id : ids) {
            UserAccount a = byId.get(id);
            String name = a == null || a.displayName() == null || a.displayName().isBlank() ? deleted : a.displayName();
            List<AttemptTracks> mine = tracks.getOrDefault(id, List.of());
            BigDecimal grade = ScormScoring.grade(c.scoreMethod(), c.attemptMethod(), c.maxPoints(), mine).orElse(null);
            Instant last = mine.stream().map(AttemptTracks::lastActivityAt).filter(t -> t != null).max(Instant::compareTo).orElse(null);
            List<String> names = groups.getOrDefault(id, List.of()).stream().map(GroupRef::name).toList();
            people.add(new Entry(nameKey(name), new PersonRow(id, name, a == null ? null : a.email(), names, state(mine), mine.size(), grade,
                    seconds.getOrDefault(id, 0L), last)));
        }
        people.sort(Comparator.comparing(Entry::key).thenComparing(e -> e.row().userId().toString()));
        return new Roster(c, List.copyOf(people));
    }

    /** {@code FINISHED} si algún intento terminó; si no, {@code IN_PROGRESS} si hay alguno; si no, {@code NOT_STARTED}. */
    static String state(List<AttemptTracks> mine) {
        if (mine.stream().anyMatch(AttemptTracks::finished)) return FINISHED;
        return mine.isEmpty() ? NOT_STARTED : IN_PROGRESS;
    }

    /** La actividad del curso; si no, 404. */
    Config config(UUID courseId, UUID itemId) {
        return activities.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(ScormInput::notFound);
    }

    /** La persona es un estudiante con matrícula vigente que quien pregunta ve; si no, 404 (no revela que existe). */
    private void requireVisible(Ctx ctx, UUID courseId, UUID userId) {
        if (!access.canSeeStudent(ctx.userId(), courseId, userId)) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    private Map<UUID, UserAccount> accountsOf(List<UUID> ids) {
        Map<UUID, UserAccount> byId = new HashMap<>();
        for (int i = 0; i < ids.size(); i += ACCOUNT_BATCH) {
            for (UserAccount a : accounts.findAllById(ids.subList(i, Math.min(ids.size(), i + ACCOUNT_BATCH)))) byId.put(a.id(), a);
        }
        return byId;
    }

    /** Sin acentos ni mayúsculas, con los espacios colapsados y acotado: el orden alfabético que ve el docente. */
    static String nameKey(String name) {
        String flat = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ").strip();
        return flat.length() <= Cursor.MAX_KEY ? flat : flat.substring(0, Cursor.MAX_KEY);
    }

    /** Posición opaca (base64url) en la tabla: {@code nombre|persona}; cualquier otra entrada ⇒ 422 {@code cursor=invalid}. */
    record Cursor(String key, UUID userId) implements Comparable<Cursor> {

        static final int MAX_KEY = 1000;

        @Override
        public int compareTo(Cursor o) {
            int cmp = key.compareTo(o.key);
            return cmp != 0 ? cmp : userId.toString().compareTo(o.userId.toString());
        }

        String encode() {
            String k = Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(("S|" + k + "|" + userId).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String raw) {
            try {
                String[] p = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
                if (p.length != 3 || !"S".equals(p[0])) throw new IllegalArgumentException();
                String k = new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8);
                if (k.length() > MAX_KEY) throw new IllegalArgumentException();
                return new Cursor(k, UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw ScormInput.invalid(List.of(new ScormInput.FieldError("cursor", "invalid")));
            }
        }
    }
}
