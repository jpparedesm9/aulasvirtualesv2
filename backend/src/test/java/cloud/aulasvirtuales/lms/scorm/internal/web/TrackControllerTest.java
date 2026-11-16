package cloud.aulasvirtuales.lms.scorm.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormAttemptFinished;
import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.scorm.ScormGradeChanged;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El guardado por {@code commit} (spec §6): fusión y normalización, secuencia (Review Focus 4), topes de tamaño (Review Focus 3),
 * elementos de la plataforma y módulos ajenos (Review Focus 5), ventana y curso de solo lectura, tiempos, intento terminado, nota y
 * eventos (Review Focus 2), revisión y vista previa.
 */
@RecordApplicationEvents
class TrackControllerTest extends ScormFixtures {

    @Autowired ApplicationEvents events;

    String item;
    String attempt;
    String sco;

    /** Actividad publicada del paquete y su primer lanzamiento como la alumna. */
    private MvcTestResult start(String folder) {
        item = playableActivity("Actividad", folder);
        var r = launched(student, item);
        attempt = TenantApi.json(r, "$.attemptId");
        sco = TenantApi.json(r, "$.startScoId");
        return r;
    }

    private MvcTestResult put(int seq, String changes) { return commit(student, item, attempt, sco, seq, changes, false); }

    private <T> T track(Class<T> type, String column) {
        return tenantQuery(type, "SELECT " + column + " FROM scorm_track WHERE attempt_id = ?::uuid AND sco_id = ?::uuid", attempt, sco);
    }

    private String stored(String element) {
        return tenantQuery(String.class, "SELECT cmi ->> ? FROM scorm_track WHERE attempt_id = ?::uuid AND sco_id = ?::uuid", element, attempt, sco);
    }

    private static String cmi(MvcTestResult r, String sco, String element) {
        return TenantApi.json(r, "$.scos['" + sco + "'].cmi['" + element + "']");
    }

    private static void assertCode(MvcTestResult r, int status, String code) {
        assertThat(r).as(TenantApi.body(r)).hasStatus(status);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo(code);
    }

    private boolean completed(String itemId) {
        List<Boolean> done = TenantApi.json(api.get(student, "/api/tenant/courses/" + courseId + "/progress"),
                "$.items[?(@.itemId=='" + itemId + "')].completed");
        return !done.isEmpty() && done.getFirst();
    }

    private long gradeEvents() {
        return events.stream(ScormGradeChanged.class).filter(e -> e.itemId().toString().equals(item)).count();
    }

    // ------------------------------------------------------------------ fusión y secuencia

    @Test
    void commitMergesNormalizesAndBumpsSeq() {
        start("una-12-sin-maestria");
        var r = put(1, "{\"cmi.core.lesson_status\":\"incomplete\",\"cmi.core.lesson_location\":\"p3\",\"cmi.suspend_data\":\"abc\"}");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.seq")).isEqualTo(1);
        assertThat(TenantApi.<Boolean>json(r, "$.attemptFinished")).isFalse();
        assertThat(TenantApi.body(r)).doesNotContain("grade");
        assertThat(track(String.class, "completion")).isEqualTo("INCOMPLETE");
        assertThat(track(Integer.class, "seq")).isEqualTo(1);

        var second = put(2, "{\"cmi.core.score.raw\":\"40\",\"cmi.core.score.min\":\"0\",\"cmi.core.score.max\":\"80\"}");
        assertThat(TenantApi.<Integer>json(second, "$.seq")).isEqualTo(2);
        assertThat(TenantApi.<Number>json(second, "$.grade").doubleValue()).isEqualTo(5.0);
        assertThat(stored("cmi.core.lesson_location")).as("fusión: lo anterior queda").isEqualTo("p3");
        assertThat(stored("cmi.core.score.raw")).isEqualTo("40");
        assertThat(track(BigDecimal.class, "score")).isEqualByComparingTo("0.5");
        assertThat(track(BigDecimal.class, "score_raw")).isEqualByComparingTo("40");
        assertThat(track(BigDecimal.class, "score_max")).isEqualByComparingTo("80");
        assertThat(track(String.class, "completion")).isEqualTo("INCOMPLETE");
        assertThat(track(Integer.class, "seq")).isEqualTo(2);
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE id = ?::uuid AND last_activity_at > started_at", attempt)).isEqualTo(1);

        var again = launched(student, item);
        assertThat(TenantApi.<Integer>json(again, "$.scos['" + sco + "'].seq")).isEqualTo(2);
        assertThat(cmi(again, sco, "cmi.core.lesson_location")).isEqualTo("p3");
        assertThat(cmi(again, sco, "cmi.core.score.raw")).isEqualTo("40");

        // Números fuera de numeric(12,4): se guardan en el cmi, pero sin columna (nunca un 500).
        var huge = put(3, "{\"cmi.core.score.raw\":\"123456789012\",\"cmi.core.score.max\":\"1e40\"}");
        assertThat(huge).as(TenantApi.body(huge)).hasStatusOk();
        assertThat(track(BigDecimal.class, "score_raw")).isNull();
        assertThat(track(BigDecimal.class, "score_max")).isNull();
        assertThat(stored("cmi.core.score.raw")).isEqualTo("123456789012");
    }

    @Test
    void commitValidatesTheBody() {
        start("una-12-sin-maestria");
        String uri = scorm(item) + "/attempts/" + attempt + "/scos/" + sco;
        assertInvalid(api.put(student, uri, "{\"changes\":{}}"), "seq", "required");
        assertInvalid(api.put(student, uri, "{\"seq\":0,\"changes\":{}}"), "seq", "range");
        assertInvalid(api.put(student, uri, "{\"seq\":1}"), "changes", "required");
        assertInvalid(api.put(student, uri, "{\"seq\":1,\"changes\":[]}"), "changes", "invalid");
        assertInvalid(api.put(student, uri, "{\"seq\":1,\"changes\":{\"cmi.core.lesson_location\":{}}}"), "changes", "invalid");
        assertInvalid(api.put(student, uri, "{\"seq\":1,\"changes\":{},\"terminate\":\"sí\"}"), "terminate", "invalid");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
    }

    @Test
    void staleSeqIs409WithTheServerState() {
        start("una-12-sin-maestria");
        assertThat(put(5, "{\"cmi.core.lesson_location\":\"p5\"}")).hasStatusOk();

        for (int stale : new int[]{5, 4, 1}) {
            var r = put(stale, "{\"cmi.core.lesson_location\":\"vieja\"}");
            assertCode(r, 409, "SCORM_STALE_COMMIT");
            assertThat(TenantApi.<Integer>json(r, "$.seq")).isEqualTo(5);
            assertThat(TenantApi.<String>json(r, "$.cmi['cmi.core.lesson_location']")).isEqualTo("p5");
            assertThat(TenantApi.<String>json(r, "$.cmi['cmi.core.entry']")).as("el CMI para recargar el módulo").isEqualTo("resume");
        }
        assertThat(stored("cmi.core.lesson_location")).as("la vieja nunca pisa").isEqualTo("p5");
        assertThat(put(6, "{\"cmi.core.lesson_location\":\"p6\"}")).hasStatusOk();
        assertThat(stored("cmi.core.lesson_location")).isEqualTo("p6");
    }

    // ------------------------------------------------------------------ topes

    @Test
    void cmiOver256KiBIs422() {
        start("una-12-sin-maestria");
        assertThat(put(1, "{\"cmi.core.lesson_location\":\"p1\"}")).hasStatusOk();
        StringBuilder changes = new StringBuilder("{");
        for (int i = 0; i < 5; i++) {
            if (i > 0) changes.append(',');
            changes.append("\"cmi.interactions.").append(i).append(".learner_response\":\"").append("x".repeat(60_000)).append('"');
        }
        changes.append('}');
        assertInvalid(put(2, changes.toString()), "cmi", "tooLarge");
        assertThat(track(Integer.class, "seq")).as("nada guardado").isEqualTo(1);
        assertThat(stored("cmi.interactions.0.learner_response")).isNull();

        // Justo por debajo del tope (sumando lo que ya había), entra.
        assertThat(put(3, "{\"cmi.interactions.0.learner_response\":\"%s\"}".formatted("x".repeat(200_000)))).hasStatusOk();
    }

    /** El cuerpo entero tiene tope (512 KiB) antes de leerlo: aunque lo que trae sea pequeño (aquí, relleno), por encima es 422. */
    @Test
    void commitBodyOver512KiBIs422BeforeParsing() {
        start("una-12-sin-maestria");
        String padded = "{\"cmi.core.lesson_location\":\"p1\"" + " ".repeat(CommitBodyLimitAdvice.MAX_BYTES) + "}";
        assertInvalid(put(1, padded), "cmi", "tooLarge");
        assertThat(rows("SELECT count(*) FROM scorm_track WHERE attempt_id = ?::uuid", attempt)).as("nada guardado").isZero();
        assertThat(put(1, "{\"cmi.core.lesson_location\":\"p1\"" + " ".repeat(400_000) + "}")).hasStatusOk();
        assertThat(stored("cmi.core.lesson_location")).isEqualTo("p1");
    }

    @Test
    void suspendDataOf64KiBIsAcceptedAndOneByteMoreIs422() {
        start("una-12-sin-maestria");
        String exactly = "ñ".repeat(32_768);   // 65 536 bytes en UTF-8 (32 768 caracteres)
        var ok = put(1, "{\"cmi.suspend_data\":\"%s\"}".formatted(exactly));
        assertThat(ok).as(TenantApi.body(ok)).hasStatusOk();
        assertThat(stored("cmi.suspend_data")).isEqualTo(exactly);

        assertInvalid(put(2, "{\"cmi.suspend_data\":\"%s\"}".formatted(exactly + "a")), "suspend_data", "tooLarge");
        assertThat(stored("cmi.suspend_data")).isEqualTo(exactly);
        assertThat(track(Integer.class, "seq")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ dueño y módulo

    @Test
    void otherPersonsAttemptIs404() {
        start("una-12-sin-maestria");
        newStudent("otra");
        String other = api.login("otra", "ClaveUser123");
        assertCode(commit(other, item, attempt, sco, 1, "{\"cmi.core.lesson_location\":\"x\"}", false), 404, "NOT_FOUND");
        assertCode(commit(teacher, item, attempt, sco, 1, "{\"cmi.core.lesson_location\":\"x\"}", false), 404, "NOT_FOUND");
        assertCode(commit(student, item, UUID.randomUUID().toString(), sco, 1, "{}", false), 404, "NOT_FOUND");
        // El intento por la ruta de otro ítem: 404.
        String another = playableActivity("Otra", "una-12-sin-maestria");
        assertCode(commit(student, another, attempt, sco, 1, "{}", false), 404, "NOT_FOUND");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
    }

    @Test
    void scoOfAnotherPackageIs404() {
        start("una-12-sin-maestria");
        String another = readyActivity("Otra", "una-12-sin-maestria");
        String foreign = currentSco(another, "I1");
        assertCode(commit(student, item, attempt, foreign, 1, "{\"cmi.core.lesson_status\":\"completed\"}", false), 404, "NOT_FOUND");
        assertCode(commit(student, item, attempt, UUID.randomUUID().toString(), 1, "{}", false), 404, "NOT_FOUND");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
    }

    @Test
    void anItemNoLongerLiveRejectsCommits() {
        start("una-12-sin-maestria");
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertCode(put(1, "{\"cmi.core.lesson_location\":\"p2\"}"), 404, "NOT_FOUND");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        assertThat(put(1, "{\"cmi.core.lesson_location\":\"p2\"}")).hasStatusOk();
    }

    @Test
    void anAttemptPointingAtAPackageOfAnotherActivityIs404() {
        start("una-12-sin-maestria");
        String another = readyActivity("Otra", "una-12-sin-maestria");
        String foreignPkg = currentPackage(another);
        // La base no ata el paquete del intento a su ítem: se fuerza por SQL lo que la aplicación ya no escribe.
        tenantSql(j -> j.update("UPDATE scorm_attempt SET package_id = ?::uuid WHERE id = ?::uuid", foreignPkg, attempt));
        assertCode(commit(student, item, attempt, currentSco(another, "I1"), 1, "{\"cmi.core.lesson_status\":\"completed\"}", false),
                404, "NOT_FOUND");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
    }

    @Test
    void assetOrFolderIs404() {
        start("varios-12-anidado");
        String pkg = currentPackage(item);
        assertCode(commit(student, item, attempt, scoId(pkg, "U1"), 1, "{\"cmi.core.lesson_status\":\"completed\"}", false), 404, "NOT_FOUND");
        assertCode(commit(student, item, attempt, scoId(pkg, "I3"), 1, "{\"cmi.core.lesson_status\":\"completed\"}", false), 404, "NOT_FOUND");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
        assertThat(commit(student, item, attempt, scoId(pkg, "I2"), 1, "{\"cmi.core.lesson_status\":\"completed\"}", false)).hasStatusOk();
    }

    @Test
    void lmsManagedElementsInACommitAreIgnored() {
        start("una-12-sin-maestria");
        var r = put(1, """
                {"cmi.core.total_time":"9999:00:00","cmi.core.student_id":"otra","cmi.core.credit":"no-credit",
                 "cmi.core.lesson_mode":"browse","cmi.launch_data":"x","cmi.learner_id":"y","nocmi.algo":"z",
                 "cmi.core.lesson_location":"p1"}""");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(tenantQuery(String.class, "SELECT cmi::text FROM scorm_track WHERE attempt_id = ?::uuid", attempt))
                .isEqualTo("{\"cmi.core.lesson_location\": \"p1\"}");
        var again = launched(student, item);
        assertThat(cmi(again, sco, "cmi.core.total_time")).isEqualTo("0000:00:00");
        assertThat(cmi(again, sco, "cmi.core.student_id")).isEqualTo(studentId.toString());
        assertThat(cmi(again, sco, "cmi.core.credit")).isEqualTo("credit");
    }

    // ------------------------------------------------------------------ ventana y curso

    @Test
    void readOnlyCourseIs409() {
        start("una-12-sin-maestria");
        closeCoursePeriod();
        assertCode(put(1, "{\"cmi.core.lesson_location\":\"p1\"}"), 409, "COURSE_READ_ONLY");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
    }

    @Test
    void closedActivityIs409() {
        start("una-12-sin-maestria");
        configure(item, "{\"openAt\":\"%s\",\"closeAt\":\"%s\"}"
                .formatted(Instant.now().minus(2, ChronoUnit.HOURS), Instant.now().minus(1, ChronoUnit.HOURS)));
        assertCode(put(1, "{\"cmi.core.lesson_location\":\"p1\"}"), 409, "SCORM_NOT_OPEN");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
    }

    // ------------------------------------------------------------------ tiempos

    @Test
    void terminateAddsTheSessionToTheTotal() {
        start("una-12-sin-maestria");
        assertThat(put(1, "{\"cmi.core.session_time\":\"0000:00:30\"}")).hasStatusOk();
        assertThat(track(Long.class, "session_seconds")).isEqualTo(30L);
        assertThat(track(Long.class, "total_seconds")).isZero();

        assertThat(commit(student, item, attempt, sco, 2, "{\"cmi.core.session_time\":\"0000:01:30\"}", true)).hasStatusOk();
        assertThat(track(Long.class, "total_seconds")).as("la sesión vale lo último que informó").isEqualTo(90L);
        assertThat(track(Long.class, "session_seconds")).isZero();

        // Un tiempo ilegible no cambia nada.
        assertThat(commit(student, item, attempt, sco, 3, "{\"cmi.core.session_time\":\"mucho\"}", true)).hasStatusOk();
        assertThat(track(Long.class, "total_seconds")).isEqualTo(90L);

        assertThat(cmi(launched(student, item), sco, "cmi.core.total_time")).isEqualTo("0000:01:30");
        assertThat(track(Long.class, "total_seconds")).as("sin sesión pendiente").isEqualTo(90L);
    }

    @Test
    void unterminatedSessionIsFoldedAtTheNextLaunch() {
        start("una-12-sin-maestria");
        assertThat(put(1, "{\"cmi.core.session_time\":\"0000:02:00\"}")).hasStatusOk();
        assertThat(track(Long.class, "session_seconds")).isEqualTo(120L);

        var again = launched(student, item);
        assertThat(cmi(again, sco, "cmi.core.total_time")).isEqualTo("0000:02:00");
        assertThat(track(Long.class, "total_seconds")).isEqualTo(120L);
        assertThat(track(Long.class, "session_seconds")).isZero();
        launched(student, item);
        assertThat(track(Long.class, "total_seconds")).as("no se suma dos veces").isEqualTo(120L);
    }

    @Test
    void terminatedSessionIsNotCountedAgainInTheNextSession() {
        start("una-12-sin-maestria");
        assertThat(commit(student, item, attempt, sco, 1, "{\"cmi.core.session_time\":\"0000:01:30\"}", true)).hasStatusOk();
        assertThat(stored("cmi.core.session_time")).as("de solo escritura: no se guarda").isNull();

        launched(student, item);
        // La sesión nueva guarda sin informar tiempo y termina sin él (muchos paquetes solo lo ponen en LMSFinish).
        assertThat(put(2, "{\"cmi.core.lesson_location\":\"p2\"}")).hasStatusOk();
        assertThat(track(Long.class, "session_seconds")).isZero();
        assertThat(commit(student, item, attempt, sco, 3, "{\"cmi.core.lesson_location\":\"p3\"}", true)).hasStatusOk();
        assertThat(track(Long.class, "total_seconds")).isEqualTo(90L);
        assertThat(cmi(launched(student, item), sco, "cmi.core.total_time")).isEqualTo("0000:01:30");
        assertThat(track(Long.class, "total_seconds")).isEqualTo(90L);
    }

    @Test
    void foldedSessionIsNotCountedAgainInTheNextSession() {
        start("una-12-sin-maestria");
        assertThat(put(1, "{\"cmi.core.session_time\":\"0000:02:00\"}")).hasStatusOk();
        launched(student, item);   // suma los 120 s pendientes
        assertThat(put(2, "{\"cmi.core.lesson_location\":\"p2\"}")).hasStatusOk();
        assertThat(track(Long.class, "session_seconds")).isZero();
        launched(student, item);
        assertThat(commit(student, item, attempt, sco, 3, "{\"cmi.core.lesson_location\":\"p3\"}", true)).hasStatusOk();
        assertThat(track(Long.class, "total_seconds")).isEqualTo(120L);
        assertThat(cmi(launched(student, item), sco, "cmi.core.total_time")).isEqualTo("0000:02:00");
    }

    @Test
    void sessionTimeOf2004IsNotStoredEither() {
        start("dos-2004-3a");
        assertThat(commit(student, item, attempt, sco, 1, "{\"cmi.session_time\":\"PT45S\",\"cmi.location\":\"x\"}", true)).hasStatusOk();
        assertThat(stored("cmi.session_time")).isNull();
        assertThat(stored("cmi.location")).isEqualTo("x");
        assertThat(track(Long.class, "total_seconds")).isEqualTo(45L);
        launched(student, item);
        assertThat(commit(student, item, attempt, sco, 2, "{\"cmi.location\":\"y\"}", true)).hasStatusOk();
        assertThat(track(Long.class, "total_seconds")).isEqualTo(45L);
    }

    // ------------------------------------------------------------------ terminar y nota

    @Test
    void completedWithRawWithoutRangeFinishesTheAttempt() {
        start("una-12-sin-maestria");
        var r = put(1, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"85\"}");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.attemptFinished")).isTrue();
        assertThat(TenantApi.<Number>json(r, "$.grade").doubleValue()).isEqualTo(8.5);
        assertThat(track(String.class, "completion")).isEqualTo("COMPLETED");
        assertThat(track(BigDecimal.class, "score")).isEqualByComparingTo("0.85");
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE id = ?::uuid AND finished_at IS NOT NULL", attempt)).isEqualTo(1);

        List<ScormAttemptFinished> finished = events.stream(ScormAttemptFinished.class).toList();
        assertThat(finished).hasSize(1);
        assertThat(finished.getFirst().attemptId()).hasToString(attempt);
        assertThat(finished.getFirst().userId()).isEqualTo(studentId);
        assertThat(finished.getFirst().courseId()).hasToString(courseId);
        assertThat(gradeEvents()).isEqualTo(1);
        assertThat(completed(item)).isTrue();

        var me = me(student, item);
        assertThat(TenantApi.<Number>json(me, "$.grade").doubleValue()).isEqualTo(8.5);
        assertThat(TenantApi.<Number>json(me, "$.attempts[0].grade").doubleValue()).isEqualTo(8.5);
        assertThat(TenantApi.<Number>json(me, "$.maxPoints").doubleValue()).isEqualTo(10.0);
    }

    @Test
    void masteryScoreBelowKeepsTheAttemptOpen() {
        start("una-12");   // masteryscore 80
        var r = put(1, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"70\"}");
        assertThat(TenantApi.<Boolean>json(r, "$.attemptFinished")).isFalse();
        assertThat(track(String.class, "success")).isEqualTo("FAILED");
        assertThat(events.stream(ScormAttemptFinished.class)).isEmpty();
    }

    @Test
    void gradeChangedIsPublishedOnlyWhenTheGradeChanges() {
        start("una-12-sin-maestria");
        assertThat(put(1, "{\"cmi.core.lesson_location\":\"p1\"}")).hasStatusOk();
        assertThat(gradeEvents()).as("sin puntaje ni terminado: sin nota").isZero();
        assertThat(put(2, "{\"cmi.core.score.raw\":\"50\"}")).hasStatusOk();
        assertThat(gradeEvents()).isEqualTo(1);
        assertThat(put(3, "{\"cmi.core.lesson_location\":\"p2\"}")).hasStatusOk();
        assertThat(put(4, "{\"cmi.core.score.raw\":\"50.0\"}")).hasStatusOk();
        assertThat(gradeEvents()).as("la misma nota").isEqualTo(1);
        assertThat(put(5, "{\"cmi.core.score.raw\":\"70\"}")).hasStatusOk();
        assertThat(gradeEvents()).isEqualTo(2);
    }

    @Test
    void commitAfterFinishingInTheSameLaunchIsKept() {
        start("una-12-sin-maestria");
        assertThat(TenantApi.<Boolean>json(put(1, "{\"cmi.core.lesson_status\":\"completed\"}"), "$.attemptFinished")).isTrue();
        var r = commit(student, item, attempt, sco, 2, "{\"cmi.core.exit\":\"\",\"cmi.core.session_time\":\"0000:00:10\"}", true);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.attemptFinished")).isTrue();
        assertThat(track(Integer.class, "seq")).isEqualTo(2);
        assertThat(track(Long.class, "total_seconds")).isEqualTo(10L);
        assertThat(events.stream(ScormAttemptFinished.class)).as("se termina una sola vez").hasSize(1);
    }

    @Test
    void reviewLaunchRejectsCommits() {
        start("una-12-sin-maestria");
        assertThat(put(1, "{\"cmi.core.lesson_status\":\"completed\"}")).hasStatusOk();
        var review = launched(student, item);
        assertThat(TenantApi.<String>json(review, "$.mode")).isEqualTo("REVIEW");
        assertCode(put(2, "{\"cmi.core.lesson_location\":\"p2\"}"), 409, "SCORM_ATTEMPT_FINISHED");
        assertThat(stored("cmi.core.lesson_location")).isNull();
    }

    @Test
    void previewCannotCommit() {
        String it = readyActivity("Vista previa", "una-12-sin-maestria");
        var r = launched(teacher, it);
        String s = TenantApi.json(r, "$.startScoId");
        assertCode(commit(teacher, it, UUID.randomUUID().toString(), s, 1, "{\"cmi.core.lesson_status\":\"completed\"}", false),
                404, "NOT_FOUND");
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
        assertThat(rows("SELECT count(*) FROM scorm_attempt")).isZero();
    }

    @Test
    void multiScoAttemptFinishesWhenEveryScoIsDone() {
        start("dos-2004-3a");
        String pkg = currentPackage(item);
        String m1 = scoId(pkg, "I1");
        String m2 = scoId(pkg, "I2");
        // M1: progreso 0.9 sobre el umbral 0.8 = completado aunque diga incompleto.
        var r1 = commit(student, item, attempt, m1, 1, "{\"cmi.completion_status\":\"incomplete\",\"cmi.progress_measure\":\"0.9\"}", false);
        assertThat(TenantApi.<Boolean>json(r1, "$.attemptFinished")).isFalse();
        // M2: aprobado por puntaje (0.75 ≥ 0.7) cuenta como hecho.
        var r2 = commit(student, item, attempt, m2, 1, "{\"cmi.score.scaled\":\"0.75\"}", false);
        assertThat(TenantApi.<Boolean>json(r2, "$.attemptFinished")).isTrue();
        assertThat(TenantApi.<Map<String, Object>>json(launched(student, item), "$.scos['" + m2 + "']")).containsEntry("status", "PASSED");
    }
}
