package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El certificado mira actividades calificables (tarea o cuestionario), no solo tareas (spec frente E2 §9): un curso con solo
 * cuestionarios puede exigir aprobación; un cuestionario cerrado sin intentos resuelve la aprobación pero no la participación (ADR-0112);
 * el barrido revisa a todas las personas matriculadas en un cierre general y solo a la persona en un cierre por excepción. Aún no hay
 * fuente real de cuestionarios: la registra aquí una falsa, con celdas y cierres que fija cada prueba.
 */
@Import({TemplateFlowTest.MemoryStorage.class, CertificateGradableActivitiesTest.FakeQuizzes.class})
class CertificateGradableActivitiesTest extends CertificateFlowSupport {

    @TestConfiguration
    static class FakeQuizzes {
        @Bean FakeQuizSource fakeQuizSource() { return new FakeQuizSource(); }
    }

    /** Fuente de tipo {@code QUIZ} en memoria: columnas vivas y visibles sin fecha, celdas {@code PENDING} salvo las fijadas. */
    static class FakeQuizSource implements ActivityGradeSource {

        static final ActivityCell PENDING = new ActivityCell(State.PENDING, null, null, null);

        record Quiz(UUID courseId, UUID itemId, String title, BigDecimal maxPoints, int position) { }

        final Map<UUID, Quiz> quizzes = new ConcurrentHashMap<>();
        /** {@code itemId → userId → celda}. */
        final Map<UUID, Map<UUID, ActivityCell>> cells = new ConcurrentHashMap<>();
        final List<Closed> closings = new CopyOnWriteArrayList<>();

        void reset() {
            quizzes.clear();
            cells.clear();
            closings.clear();
        }

        void cell(UUID itemId, UUID userId, ActivityCell cell) {
            cells.computeIfAbsent(itemId, k -> new ConcurrentHashMap<>()).put(userId, cell);
        }

        @Override public ItemKind kind() { return ItemKind.QUIZ; }

        @Override
        public List<ActivityColumn> columns(UUID courseId, Instant now) {
            return quizzes.values().stream().filter(q -> q.courseId().equals(courseId))
                    .map(q -> new ActivityColumn(q.itemId(), ItemKind.QUIZ, q.title(), q.maxPoints(), null, null, true, true, null, 0,
                            q.position()))
                    .toList();
        }

        @Override
        public Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now) {
            Map<UUID, List<ActivityColumn>> out = new LinkedHashMap<>();
            for (UUID c : courseIds) {
                List<ActivityColumn> cols = columns(c, now);
                if (!cols.isEmpty()) out.put(c, cols);
            }
            return out;
        }

        @Override
        public Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now) {
            Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
            for (UUID u : userIds) out.put(u, mine(courseId, u));
            return out;
        }

        @Override
        public Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now) {
            Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
            for (UUID c : courseIds) out.put(c, mine(c, userId));
            return out;
        }

        @Override
        public List<Closed> closedBetween(Instant after, Instant upTo) {
            return closings.stream().filter(c -> c.at().isAfter(after) && !c.at().isAfter(upTo)).toList();
        }

        private Map<UUID, ActivityCell> mine(UUID courseId, UUID userId) {
            Map<UUID, ActivityCell> out = new HashMap<>();
            for (Quiz q : quizzes.values()) {
                if (!q.courseId().equals(courseId)) continue;
                out.put(q.itemId(), cells.getOrDefault(q.itemId(), Map.of()).getOrDefault(userId, PENDING));
            }
            return out;
        }
    }

    static final ActivityCell MISSED = new ActivityCell(State.MISSED, null, null, null);

    @Autowired FakeQuizSource source;
    @Autowired CertificateJobs jobs;
    @Autowired ProgressRecorder progress;
    @Autowired PlatformTransactionManager txm;
    @Autowired DataSource dataSource;

    @BeforeEach
    void noQuizzes() { source.reset(); }

    // ---- un curso con solo cuestionarios puede exigir aprobación, y el conteo de los ajustes los cuenta

    @Test
    void approvalAcceptsACourseWhoseOnlyGradedItemsAreQuizzes() {
        UUID quiz = quiz("Parcial", 10);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":true,"requiredItems":1,"requiredAssignments":1}""");
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.approval").isEqualTo("IN_PROGRESS");

        source.cell(quiz, uuid(studentId), graded(8));
        participated(studentId, quiz);   // el primer intento enviado completa el ítem
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","requiredDone":1,"requiredTotal":1,"grade":{"percent":80}}""");
    }

    // ---- ADR-0112: un cuestionario cerrado sin intentos está resuelto para aprobar, no para participar

    @Test
    void missedQuizResolvesApprovalNotParticipation() {
        String essay = assignment("Ensayo");
        UUID quiz = quiz("Parcial", 10);
        assertThat(configure(teacher, settings(true, true, null, 40, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"IN_PROGRESS","approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2}""");

        source.cell(quiz, uuid(studentId), MISSED);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"IN_PROGRESS","approval":"QUALIFIED","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Parcial"}],
                 "grade":{"percent":45}}""");   // 9 de 20
    }

    // ---- barrido: un cierre general revisa a todas las personas matriculadas, también a quien ya rindió

    @Test
    void closeWithEveryoneQueuesPeopleWhoAlreadyTookIt() {
        String beto = api.createUser(admin, "beto");
        enrol(beto, "student", false);
        assignment("Ensayo");
        UUID quiz = quiz("Parcial", 10);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        assertThat(sweep(now)).isZero();   // primer uso: empieza a contar desde ahora

        source.cell(quiz, uuid(studentId), graded(8));
        source.cell(quiz, uuid(beto), graded(6));
        // el cierre por excepción de Beto y el general caen en el mismo tramo: cada persona, una vez
        source.closings.add(new Closed(uuid(courseId), quiz, uuid(beto), false, now.plus(30, ChronoUnit.MINUTES)));
        source.closings.add(new Closed(uuid(courseId), quiz, null, true, now.plus(1, ChronoUnit.HOURS)));
        clearQueue();

        assertThat(sweep(now.plus(2, ChronoUnit.HOURS))).isEqualTo(2);
        assertThat(queuedUsers()).containsExactlyInAnyOrder(uuid(studentId), uuid(beto));
        clearQueue();
        assertThat(sweep(now.plus(3, ChronoUnit.HOURS))).isZero();   // el cursor avanzó: el mismo cierre no vuelve a encolar
        assertThat(queuedUsers()).isEmpty();
    }

    // ---- barrido: un cierre por excepción solo revisa a esa persona

    @Test
    void perPersonCloseQueuesOnlyThatPerson() {
        String beto = api.createUser(admin, "beto");
        enrol(beto, "student", false);
        assignment("Ensayo");
        UUID quiz = quiz("Parcial", 10);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        assertThat(sweep(now)).isZero();

        // la alumna sigue con el cuestionario abierto (PENDING); a Beto se le cerró por su excepción
        source.cell(quiz, uuid(beto), MISSED);
        source.closings.add(new Closed(uuid(courseId), quiz, uuid(beto), false, now.plus(1, ChronoUnit.HOURS)));
        clearQueue();

        assertThat(sweep(now.plus(2, ChronoUnit.HOURS))).isEqualTo(1);
        assertThat(queuedUsers()).containsExactly(uuid(beto));
    }

    // ---- cursos solo con tareas: el mismo resultado que antes (CertificateGradebookTest.closingAnOptionalTaskWithoutSubmissionEnqueues)

    @Test
    void assignmentOnlyCoursesBehaveAsBefore() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String essay = assignment("Ensayo");
        String optional = assignment("Opcional", 10, now.plus(1, ChronoUnit.HOURS));
        required(optional, false);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"requiredItems":1,"requiredAssignments":1}""");
        assertThat(sweep(now)).isZero();
        submitAndGrade(essay, 9);
        clearQueue();
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.approval").isEqualTo("IN_PROGRESS");

        Instant later = now.plus(2, ChronoUnit.HOURS);
        doReturn(later).when(clock).now();
        assertThat(sweep(later)).isEqualTo(1);
        assertThat(queuedUsers()).containsExactly(uuid(studentId));
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"NOT_REACHED","grade":{"percent":45,"awaitingSubmission":0}}""");   // 9 de 20
    }

    // ---- ayudas

    /** Ítem QUIZ publicado al final de la sección (obligatorio por defecto) y su columna en la fuente falsa. */
    UUID quiz(String title, int maxPoints) {
        UUID id = UUID.randomUUID();
        int position = sql(j -> {
            Integer next = j.queryForObject("SELECT coalesce(max(position) + 1, 0) FROM course_item WHERE section_id = ?::uuid",
                    Integer.class, sectionId);
            j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, status, publish_at, block) "
                    + "VALUES (?, ?, ?::uuid, ?::uuid, 'QUIZ', ?, ?, 'PUBLISHED', now(), 'ASSESSMENT')",
                    id, t.tenantId(), courseId, sectionId, title, next);
            return next;
        });
        source.quizzes.put(id, new FakeQuizSource.Quiz(uuid(courseId), id, title, BigDecimal.valueOf(maxPoints), position));
        return id;
    }

    static ActivityCell graded(int points) {
        return new ActivityCell(State.GRADED, BigDecimal.valueOf(points), null, Instant.now());
    }

    void participated(String userId, UUID itemId) {
        TenantContext.runAs(t.tenantId(), () -> new TransactionTemplate(txm).executeWithoutResult(
                s -> progress.activityParticipated(uuid(userId), uuid(courseId), itemId)));
    }

    MvcTestResult me() { return api.get(student, certificate() + "/me"); }

    void required(String itemId, boolean required) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/required-for-certificate", "{\"required\":%s}".formatted(required)))
                .hasStatusOk();
    }

    void submitAndGrade(String task, int points) {
        assertThat(api.put(student, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}"))
                .hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":" + points + "}"))
                .hasStatusOk();
    }

    List<UUID> queuedUsers() { return sql(j -> j.queryForList("SELECT user_id FROM certificate_check ORDER BY user_id", UUID.class)); }

    int sweep(Instant now) { return TenantContext.runAs(t.tenantId(), () -> jobs.sweepClosedAssignments(now)); }

    void clearQueue() { sql(j -> j.update("DELETE FROM certificate_check")); }

    static UUID uuid(String id) { return UUID.fromString(id); }

    <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }
}
