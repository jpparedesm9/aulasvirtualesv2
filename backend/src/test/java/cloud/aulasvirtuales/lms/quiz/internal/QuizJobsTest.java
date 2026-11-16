package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizAttemptSubmitted;
import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Las tareas periódicas del cuestionario (spec §7 y §9): el envío automático de los intentos vencidos y de los de un curso de periodo
 * cerrado (con lo guardado), el recordatorio 24 h antes del cierre (una vez, a quien no tiene intentos enviados), el borrado de las
 * vistas previas de más de 24 h y de las importaciones vencidas, y el barrido diario de imágenes que ya nadie usa.
 */
@RecordApplicationEvents
class QuizJobsTest extends QuizFlowSupport {

    private static final String REMINDER = "quiz.reminder";

    @Autowired QuizJobs jobs;
    @Autowired AttemptStore attempts;
    @Autowired ApplicationEvents events;
    @Autowired Assets assets;

    String quizId;
    String trueFalse;

    @BeforeEach
    void publishedQuiz() {
        trueFalse = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        quizId = newQuiz(courseId, "Parcial");
        structure(quizId, "[{\"questionId\":\"%s\",\"points\":2}]".formatted(trueFalse));
        publish(quizId);
    }

    // ------------------------------------------------------------------ envío automático

    @Test
    void overdueAttemptsAreSubmittedWithWhatWasSaved() {
        String id = started(student);
        assertThat(answer(student, id, "{\"type\":\"bool\",\"value\":true}", 1)).hasStatus(204);
        String preview = TenantApi.json(api.post(teacher, quiz(quizId) + "/preview", "{}"), "$.attemptId");   // aún con tiempo
        tenantSql(j -> j.update("UPDATE quiz_attempt SET deadline_at = now() - interval '1 minute' WHERE id = ?::uuid", id));
        Instant deadline = tenantQuery(java.sql.Timestamp.class, "SELECT deadline_at FROM quiz_attempt WHERE id = ?::uuid", id).toInstant();
        events.clear();

        tick(Instant.now());

        assertThat(state(id)).isEqualTo("GRADED");
        assertThat(tenantQuery(java.math.BigDecimal.class, "SELECT raw_points FROM quiz_attempt WHERE id = ?::uuid", id))
                .isEqualByComparingTo("2");
        assertThat(tenantQuery(java.sql.Timestamp.class, "SELECT submitted_at FROM quiz_attempt WHERE id = ?::uuid", id).toInstant())
                .isEqualTo(deadline);                                         // llegó vencido: se envía a su hora límite
        assertThat(events.stream(QuizAttemptSubmitted.class).map(QuizAttemptSubmitted::attemptId)).containsExactly(UUID.fromString(id));
        assertThat(events.stream(QuizGradeChanged.class).map(QuizGradeChanged::userId)).containsExactly(studentId);
        assertThat(state(preview)).isEqualTo("IN_PROGRESS");                // no venció: sigue en curso

        events.clear();
        tick(Instant.now());                                                   // idempotente
        assertThat(events.stream(QuizAttemptSubmitted.class)).isEmpty();
    }

    @Test
    void theOverdueBatchIsCappedOldestDeadlineFirst() {
        newStudent("beto");
        String older = started(student);
        String newer = started(api.login("beto", "ClaveUser123"));
        tenantSql(j -> {
            j.update("UPDATE quiz_attempt SET deadline_at = now() - interval '5 minutes' WHERE id = ?::uuid", older);
            j.update("UPDATE quiz_attempt SET deadline_at = now() - interval '1 minute' WHERE id = ?::uuid", newer);
        });
        assertThat(TenantContext.runAs(t.tenantId(), () -> attempts.overdueIds(Instant.now(), 1))).containsExactly(UUID.fromString(older));
        assertThat(TenantContext.runAs(t.tenantId(), () -> attempts.overdueIds(Instant.now(), 5)))
                .containsExactly(UUID.fromString(older), UUID.fromString(newer));
    }

    @Test
    void anOverduePreviewIsSubmittedWithoutEvents() {
        String preview = TenantApi.json(api.post(teacher, quiz(quizId) + "/preview", "{}"), "$.attemptId");
        tenantSql(j -> j.update("UPDATE quiz_attempt SET deadline_at = now() - interval '1 minute' WHERE id = ?::uuid", preview));
        events.clear();
        tick(Instant.now());
        assertThat(state(preview)).isEqualTo("GRADED");
        assertThat(events.stream(QuizAttemptSubmitted.class)).isEmpty();
        assertThat(events.stream(QuizGradeChanged.class)).isEmpty();
    }

    @Test
    void aClosedPeriodSubmitsEveryAttemptInProgressWithWhatWasSaved() {
        String id = started(student);                                          // sin límite de tiempo ni cierre: nunca vence
        assertThat(answer(student, id, "{\"type\":\"bool\",\"value\":true}", 1)).hasStatus(204);
        closeCoursePeriod();
        var late = answer(student, id, "{\"type\":\"bool\",\"value\":false}", 2);
        assertThat(late).hasStatus(409);
        assertThat(TenantApi.<String>json(late, "$.code")).isEqualTo("COURSE_READ_ONLY");
        events.clear();

        tick(Instant.now());

        assertThat(state(id)).isEqualTo("GRADED");
        assertThat(tenantQuery(java.math.BigDecimal.class, "SELECT raw_points FROM quiz_attempt WHERE id = ?::uuid", id))
                .isEqualByComparingTo("2");                                    // lo guardado antes del cierre
        assertThat(events.stream(QuizAttemptSubmitted.class).map(QuizAttemptSubmitted::attemptId)).containsExactly(UUID.fromString(id));
        // y la revisión ya se lee, aunque el curso sea de solo lectura
        assertThat(api.get(student, quiz(quizId) + "/attempts/" + id)).hasStatusOk();
    }

    // ------------------------------------------------------------------ recordatorio

    @Test
    void theReminderGoesOnceToWhoHasNoSubmittedAttempt() {
        String beto = enrolStudent("beto");
        closeIn(Duration.ofHours(10));
        assertThat(api.post(student, quiz(quizId) + "/attempts/" + started(student) + "/submit", "{}")).hasStatusOk();

        tick(Instant.now());
        tick(Instant.now().plusSeconds(60));

        assertThat(notices(student)).isEmpty();
        assertThat(notices(beto)).containsExactly("/courses/" + courseId + "/learn?item=" + quizId);
        assertThat(notices(teacher)).isEmpty();
        assertThat(reminded()).isTrue();
    }

    @Test
    void theGeneralReminderSkipsWhoseOwnCloseIsOutsideTheWindow() {
        UUID betoId = newStudent("beto");                                       // su excepción cierra en 3 días
        UUID carlaId = newStudent("carla");                                     // la suya, en 5 h: también le toca
        UUID darioId = newStudent("dario");                                     // la suya ya cerró
        closeIn(Duration.ofHours(10));
        override(betoId, Duration.ofDays(3));
        override(carlaId, Duration.ofHours(5));
        override(darioId, Duration.ofHours(-1));

        tick(Instant.now());

        assertThat(notices(student)).hasSize(1);
        assertThat(notices(api.login("carla", "ClaveUser123"))).hasSize(1);
        assertThat(notices(api.login("beto", "ClaveUser123"))).isEmpty();
        assertThat(notices(api.login("dario", "ClaveUser123"))).isEmpty();
    }

    @Test
    void theReminderWaitsForTheWindowSkipsAClosedPeriodAndRearmsWhenTheCloseMoves() {
        closeIn(Duration.ofHours(30));
        tick(Instant.now());
        assertThat(reminded()).isFalse();

        tick(Instant.now().plus(Duration.ofHours(7)));                       // faltan 23 h
        assertThat(notices(student)).hasSize(1);

        closeIn(Duration.ofHours(5));                                          // otro cierre: vuelve a avisar
        assertThat(reminded()).isFalse();
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        tick(Instant.now());
        assertThat(notices(student)).hasSize(1);                               // periodo cerrado: ni aviso ni marca
        assertThat(reminded()).isFalse();

        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        tick(Instant.now());
        assertThat(notices(student)).hasSize(2);
        assertThat(reminded()).isTrue();
    }

    @Test
    void anExceptionGetsItsOwnReminderOnceAtItsOwnClose() {
        UUID betoId = newStudent("beto");                                       // su excepción cierra en 5 h; el cierre general, en 3 días
        UUID carlaId = newStudent("carla");                                     // la suya cierra en 3 días: aún no
        closeIn(Duration.ofDays(3));
        override(betoId, Duration.ofHours(5));
        override(carlaId, Duration.ofDays(3));

        tick(Instant.now());
        tick(Instant.now().plusSeconds(60));                                    // ni el general ni una segunda pasada repiten

        assertThat(notices(api.login("beto", "ClaveUser123"))).hasSize(1);
        assertThat(notices(api.login("carla", "ClaveUser123"))).isEmpty();
        assertThat(notices(student)).isEmpty();
        assertThat(reminded()).isFalse();                                       // la marca general no se tocó
        assertThat(overrideReminded(betoId)).isTrue();
        assertThat(overrideReminded(carlaId)).isFalse();
    }

    @Test
    void theExceptionReminderSkipsWhoSubmittedOrIsNotEnrolled() {
        UUID betoId = newStudent("beto");
        closeIn(Duration.ofDays(3));
        override(betoId, Duration.ofHours(5));
        override(studentId, Duration.ofHours(6));
        assertThat(api.post(student, quiz(quizId) + "/attempts/" + started(student) + "/submit", "{}")).hasStatusOk();
        tenantSql(j -> j.update("UPDATE enrollment SET status = 'SUSPENDED', effective = false WHERE user_id = ?::uuid", betoId.toString()));

        tick(Instant.now());

        assertThat(notices(student)).isEmpty();
        assertThat(notices(api.login("beto", "ClaveUser123"))).isEmpty();
    }

    @Test
    void whoseExceptionAndGeneralCloseBothFallInTheWindowGetsOneReminder() {
        UUID betoId = newStudent("beto");
        closeIn(Duration.ofHours(10));
        override(betoId, Duration.ofHours(5));

        tick(Instant.now());
        tick(Instant.now().plusSeconds(60));

        assertThat(notices(api.login("beto", "ClaveUser123"))).hasSize(1);
        assertThat(notices(student)).hasSize(1);
    }

    /** Revisión: avisado al cierre de su excepción, el recordatorio general que entra después en la ventana no se lo repite. */
    @Test
    void anExceptionClosingFirstIsNotRemindedAgainByTheLaterGeneralReminder() {
        UUID betoId = newStudent("beto");
        closeIn(Duration.ofHours(30));
        override(betoId, Duration.ofHours(10));
        Instant now = Instant.now();

        tick(now);                                    // solo la excepción cae en la ventana
        assertThat(overrideReminded(betoId)).isTrue();
        tick(now.plus(Duration.ofHours(7)));          // ahora entra el cierre general: avisa a los demás, no a Beto

        assertThat(notices(api.login("beto", "ClaveUser123"))).hasSize(1);
        assertThat(notices(student)).hasSize(1);
    }

    @Test
    void movingTheExceptionCloseRearmsItsReminder() {
        UUID betoId = newStudent("beto");
        closeIn(Duration.ofDays(3));
        override(betoId, Duration.ofHours(5));
        tick(Instant.now());
        assertThat(overrideReminded(betoId)).isTrue();

        override(betoId, Duration.ofHours(8));                                  // otro cierre propio: vuelve a avisar
        assertThat(overrideReminded(betoId)).isFalse();
        tick(Instant.now());
        assertThat(notices(api.login("beto", "ClaveUser123"))).hasSize(2);
    }

    // ------------------------------------------------------------------ limpiezas

    @Test
    void previewsOlderThan24HoursAreDeleted() {
        String old = TenantApi.json(api.post(teacher, quiz(quizId) + "/preview", "{}"), "$.attemptId");
        assertThat(api.post(teacher, quiz(quizId) + "/attempts/" + old + "/submit", "{}")).hasStatusOk();
        String recent = TenantApi.json(api.post(teacher, quiz(quizId) + "/preview", "{}"), "$.attemptId");
        String real = started(student);
        tenantSql(j -> j.update("UPDATE quiz_attempt SET started_at = now() - interval '25 hours' WHERE id IN (?::uuid, ?::uuid)", old, real));

        tick(Instant.now());

        assertThat(exists(old)).isFalse();
        assertThat(exists(recent)).isTrue();
        assertThat(exists(real)).isTrue();                                     // un intento real nunca se borra
    }

    @Test
    void expiredImportsAreDeleted() {
        tenantSql(j -> {
            j.update("""
                    INSERT INTO quiz_import(id, tenant_id, course_id, user_id, format, content, expires_at)
                    VALUES (?, ?, ?::uuid, ?, 'GIFT', '\\x00', now() - interval '1 minute')""", UUID.randomUUID(), t.tenantId(), courseId, teacherId);
            j.update("""
                    INSERT INTO quiz_import(id, tenant_id, course_id, user_id, format, content, expires_at)
                    VALUES (?, ?, ?::uuid, ?, 'XML', '\\x00', now() + interval '10 minutes')""", UUID.randomUUID(), t.tenantId(), courseId, studentId);
        });
        tick(Instant.now());
        assertThat(tenantQuery(String.class, "SELECT string_agg(format, ',') FROM quiz_import")).isEqualTo("XML");
    }

    @Test
    void imagesNobodyUsesAreSweptDailyAfter24Hours() {
        UUID onQuestion = image("pregunta.png");
        UUID onSnapshot = image("foto.png");
        UUID orphan = image("huerfana.png");
        UUID otherPurpose = image("material.png", AssetPurpose.COURSE_MATERIAL);
        // la foto del intento guarda la imagen que tenía la pregunta al empezar; luego la pregunta cambia de imagen
        tenantSql(j -> j.update("UPDATE quiz_question SET images = jsonb_build_array(?::text) WHERE id = ?::uuid", onSnapshot.toString(), trueFalse));
        started(student);
        tenantSql(j -> j.update("UPDATE quiz_question SET images = jsonb_build_array(?::text) WHERE id = ?::uuid", onQuestion.toString(), trueFalse));

        assertThat(cleanup(Instant.now())).isZero();                            // recién subidas: aún pueden adjuntarse
        assertThat(cleanup(Instant.now().plus(Duration.ofHours(25)))).isEqualTo(1);
        assertThat(assetExists(orphan)).isFalse();
        assertThat(assetExists(onQuestion)).isTrue();
        assertThat(assetExists(onSnapshot)).isTrue();
        assertThat(assetExists(otherPurpose)).isTrue();
        assertThat(cleanup(Instant.now().plus(Duration.ofHours(25)))).isZero();  // idempotente
    }

    // ------------------------------------------------------------------ ayudas

    private void tick(Instant at) { TenantContext.runAs(t.tenantId(), () -> jobs.tick(at)); }

    private int cleanup(Instant at) { return TenantContext.runAs(t.tenantId(), () -> jobs.cleanupImages(at)); }

    private String started(String token) {
        var r = api.post(token, quiz(quizId) + "/attempts", "{}");
        assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        return TenantApi.json(r, "$.attemptId");
    }

    private MvcTestResult answer(String token, String attemptId, String response, int seq) {
        return api.put(token, quiz(quizId) + "/attempts/" + attemptId + "/answers/0", "{\"response\":%s,\"seq\":%d}".formatted(response, seq));
    }

    private String state(String attemptId) {
        return tenantQuery(String.class, "SELECT state FROM quiz_attempt WHERE id = ?::uuid", attemptId);
    }

    private boolean exists(String attemptId) {
        return tenantQuery(Integer.class, "SELECT count(*) FROM quiz_attempt WHERE id = ?::uuid", attemptId) == 1;
    }

    private void closeIn(Duration d) {
        var r = api.patch(teacher, quiz(quizId), "{\"closeAt\":\"%s\"}".formatted(Instant.now().plus(d).truncatedTo(ChronoUnit.SECONDS)));
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    private void override(UUID userId, Duration closeIn) {
        var r = api.put(teacher, quiz(quizId) + "/overrides/" + userId,
                "{\"closeAt\":\"%s\"}".formatted(Instant.now().plus(closeIn).truncatedTo(ChronoUnit.SECONDS)));
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    private boolean overrideReminded(UUID userId) {
        return tenantQuery(Boolean.class, "SELECT reminder_sent_at IS NOT NULL FROM quiz_override WHERE item_id = ?::uuid AND user_id = ?::uuid",
                quizId, userId.toString());
    }

    private boolean reminded() {
        return tenantQuery(Boolean.class, "SELECT reminder_sent_at IS NOT NULL FROM quiz_activity WHERE item_id = ?::uuid", quizId);
    }

    private List<String> notices(String token) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type=='" + REMINDER + "')].link");
    }

    private String enrolStudent(String username) {
        UUID id = UUID.fromString(api.createUser(admin, username));
        enrol(courseId, id, "student");
        return api.login(username, "ClaveUser123");
    }

    private UUID image(String filename) { return image(filename, AssetPurpose.QUIZ_IMAGE); }

    private UUID image(String filename, AssetPurpose purpose) {
        byte[] bytes = ("imagen " + filename).getBytes(StandardCharsets.UTF_8);
        return TenantContext.runAs(t.tenantId(), () -> {
            UploadTicket ticket = assets.requestUpload(
                    new UploadRequest(filename, "image/png", bytes.length, UploadRequest.Visibility.PRIVATE, purpose), teacherId);
            storage.put(ticket.uploadUrl().substring("memory://put/".length()), "image/png", bytes);
            assets.complete(ticket.assetId());
            return ticket.assetId();
        });
    }

    private boolean assetExists(UUID id) { return TenantContext.runAs(t.tenantId(), () -> assets.find(id).isPresent()); }
}
