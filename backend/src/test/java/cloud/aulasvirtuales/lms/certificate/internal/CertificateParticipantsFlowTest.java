package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/** Lista de participantes del certificado (gestión del curso) y visto bueno en bloque. */
class CertificateParticipantsFlowTest extends CertificateFlowSupport {

    @Autowired DataSource dataSource;

    MvcTestResult participants(String token, String query) { return api.get(token, certificate() + "/participants" + query); }

    MvcTestResult endorse(String token, boolean endorsed, String... userIds) {
        String ids = Arrays.stream(userIds).map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
        return api.put(token, certificate() + "/endorsements", "{\"userIds\":[%s],\"endorsed\":%s}".formatted(ids, endorsed));
    }

    List<String> names(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.rows[*].displayName");
    }

    /** Usuario nuevo matriculado como estudiante; devuelve el id de la matrícula. */
    String enrolStudent(String userId) {
        var r = api.post(admin, base() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(userId));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    void complete(String token, String itemId) {
        assertThat(api.post(token, base() + "/items/" + itemId + "/progress/complete", "{}")).hasStatusOk();
    }

    String group(String name, String... userIds) {
        var r = api.post(admin, base() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(api.post(admin, base() + "/groups/" + id + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}"))
                .hasStatusOk();
        return id;
    }

    void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    @Test
    void listsStudentsWithTheirStatus() {
        String reading = link("Lectura");
        String essay = assignment("Ensayo");
        String betoId = api.createUser(admin, "beto");
        String carlaId = api.createUser(admin, "carla");
        enrolStudent(betoId);
        enrolStudent(carlaId);
        String beto = api.login("beto", "ClaveUser123");
        assertThat(configure(teacher, settings(true, true, null, 60, false))).hasStatusOk();

        complete(student, reading);
        assertThat(api.put(student, base() + "/assignments/" + essay + "/submission",
                "{\"text\":\"Mi ensayo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + essay + "/submissions/" + studentId + "/grade", "{\"points\":8}"))
                .hasStatusOk();
        complete(beto, reading);
        assertThat(api.put(beto, base() + "/assignments/" + essay + "/submission",
                "{\"text\":\"Otro ensayo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();

        var r = participants(teacher, "");
        // la docente y el «Profesor sin edición» están matriculados y no salen; orden por nombre
        assertThat(names(r)).containsExactly("Usuario alumna", "Usuario beto", "Usuario carla");
        assertThat(r).bodyJson().isLenientlyEqualTo("""
                {"restricted":false,"rows":[
                  {"userId":"%s","username":"alumna","groups":[],"enrolmentStatus":"ACTIVE","requiredDone":2,"requiredTotal":2,
                   "attendance":{"held":0,"attended":0,"percent":null},"grade":{"percent":80,"ungraded":0,"awaitingSubmission":0},
                   "endorsed":false,"endorsedBy":null,"endorsedAt":null,"participation":"QUALIFIED","approval":"QUALIFIED"},
                  {"userId":"%s","requiredDone":2,"requiredTotal":2,"grade":{"percent":null,"ungraded":1,"awaitingSubmission":0},
                   "participation":"QUALIFIED","approval":"AWAITING_GRADING"},
                  {"userId":"%s","requiredDone":0,"requiredTotal":2,"grade":{"percent":null,"ungraded":0,"awaitingSubmission":1},
                   "participation":"IN_PROGRESS","approval":"IN_PROGRESS"}]}""".formatted(studentId, betoId, carlaId));
    }

    @Test
    void listWithoutApprovalHasNoGrade() {
        assertThat(participants(teacher, "")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"restricted":false,"rows":[{"userId":"%s","grade":null,"participation":"NOT_ENABLED","approval":"NOT_ENABLED"}]}"""
                .formatted(studentId));
    }

    @Test
    void suspendedAndExpiredStayInTheList() {
        String suspended = api.createUser(admin, "suspendida");
        enrol(suspended, "student", true);
        String expired = api.createUser(admin, "vencida");
        String expiredEnrolment = enrolStudent(expired);
        assertThat(api.patch(admin, base() + "/enrollments/" + expiredEnrolment,
                "{\"endsAt\":\"%s\"}".formatted(Instant.now().minus(1, ChronoUnit.DAYS)))).hasStatusOk();
        String removed = api.createUser(admin, "borrada");
        String removedEnrolment = enrolStudent(removed);
        assertThat(api.delete(admin, base() + "/enrollments/" + removedEnrolment)).hasStatus(204);

        var r = participants(teacher, "");
        assertThat(names(r)).containsExactly("Usuario alumna", "Usuario suspendida", "Usuario vencida");
        assertThat(r).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","enrolmentStatus":"ACTIVE"},{"userId":"%s","enrolmentStatus":"SUSPENDED"},
                         {"userId":"%s","enrolmentStatus":"EXPIRED"}]}""".formatted(studentId, suspended, expired));
    }

    @Test
    void restrictedTeacherSeesOnlyHisGroup() {
        String b1 = api.createUser(admin, "alumnob");
        enrolStudent(b1);
        String groupA = group("A", studentId, assistantId);
        group("B", b1);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        assertThat(configure(teacher, settings(true, false, null, 70, true))).hasStatusOk();

        var mine = participants(assistant, "");
        assertThat(mine).bodyJson().extractingPath("$.restricted").isEqualTo(true);
        assertThat(names(mine)).containsExactly("Usuario alumna");
        assertThat(mine).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","groups":[{"id":"%s","name":"A"}]}]}""".formatted(studentId, groupA));
        // la docente sin paralelo no está restringida
        var all = participants(teacher, "");
        assertThat(all).bodyJson().extractingPath("$.restricted").isEqualTo(false);
        assertThat(names(all)).containsExactly("Usuario alumna", "Usuario alumnob");

        // todo o nada: un id ajeno tumba la petición entera, sin cambiar a nadie
        assertThat(endorse(assistant, true, studentId, b1)).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
        assertThat(participants(teacher, "")).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"endorsed":false},{"endorsed":false}]}""");
        // alguien que no es estudiante del curso tampoco se puede marcar
        assertThat(endorse(teacher, true, studentId, teacherId)).hasStatus(404);
        assertThat(endorse(teacher, true, UUID.randomUUID().toString())).hasStatus(404);
        // los suyos sí
        assertThat(endorse(assistant, true, studentId)).hasStatusOk().bodyJson().extractingPath("$.changed").isEqualTo(1);
    }

    /** Ruling 14: un estudiante de otro paralelo que además es «Profesor» del curso no se cuela como «personal». */
    @Test
    void restrictedTeacherDoesNotSeeAStudentOfAnotherGroupWhoIsAlsoStaff() {
        String b1 = api.createUser(admin, "alumnob");
        enrolStudent(b1);
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Docentes\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatusOk();
        assertThat(api.post(admin, base() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"teacher\"}".formatted(cohort)))
                .hasStatus(201);
        group("A", studentId, assistantId);
        group("B", b1);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        assertThat(configure(teacher, settings(true, false, null, 70, true))).hasStatusOk();

        assertThat(names(participants(assistant, ""))).containsExactly("Usuario alumna");
        assertThat(names(participants(assistant, "?state=all"))).containsExactly("Usuario alumna");
        assertThat(endorse(assistant, true, b1)).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
        assertThat(endorse(assistant, true, studentId, b1)).hasStatus(404);
        // sin restricción sí sale (es estudiante del curso) y se puede marcar
        assertThat(names(participants(teacher, ""))).containsExactly("Usuario alumna", "Usuario alumnob");
        assertThat(endorse(teacher, true, b1)).hasStatusOk().bodyJson().extractingPath("$.changed").isEqualTo(1);
    }

    @Test
    void endorseAndRetractInBulk() {
        String betoId = api.createUser(admin, "beto");
        enrolStudent(betoId);
        assertThat(configure(teacher, settings(true, false, null, 70, true))).hasStatusOk();
        assertThat(participants(teacher, "")).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"endorsed":false,"participation":"AWAITING_ENDORSEMENT"},
                         {"endorsed":false,"participation":"AWAITING_ENDORSEMENT"}]}""");

        assertThat(endorse(teacher, true, studentId, betoId)).hasStatusOk().bodyJson().isEqualTo("{\"changed\":2}");
        var r = participants(teacher, "");
        assertThat(r).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","endorsed":true,"endorsedBy":"Usuario profe","participation":"QUALIFIED"},
                         {"userId":"%s","endorsed":true,"endorsedBy":"Usuario profe","participation":"QUALIFIED"}]}"""
                .formatted(studentId, betoId));
        assertThat(TenantApi.<List<String>>json(r, "$.rows[*].endorsedAt")).allSatisfy(at -> assertThat(at).isNotBlank());

        // repetir no cambia nada, también con ids repetidos
        assertThat(endorse(assistant, true, studentId, betoId, betoId)).hasStatusOk().bodyJson().isEqualTo("{\"changed\":0}");
        assertThat(participants(teacher, "")).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"endorsedBy":"Usuario profe"},{"endorsedBy":"Usuario profe"}]}""");

        assertThat(endorse(teacher, false, studentId, betoId)).hasStatusOk().bodyJson().isEqualTo("{\"changed\":2}");
        assertThat(participants(teacher, "")).bodyJson().isLenientlyEqualTo("""
                {"rows":[{"endorsed":false,"endorsedBy":null,"endorsedAt":null,"participation":"AWAITING_ENDORSEMENT"},
                         {"endorsed":false,"endorsedBy":null,"endorsedAt":null,"participation":"AWAITING_ENDORSEMENT"}]}""");
        assertThat(endorse(teacher, false, studentId)).hasStatusOk().bodyJson().isEqualTo("{\"changed\":0}");
    }

    @Test
    void endorsingAllowedWhenPeriodClosed() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        assertThat(endorse(teacher, true, studentId)).hasStatusOk().bodyJson().isEqualTo("{\"changed\":1}");
        assertThat(participants(teacher, "")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","endorsed":true}]}""".formatted(studentId));
        assertThat(endorse(assistant, false, studentId)).hasStatusOk().bodyJson().isEqualTo("{\"changed\":1}");
    }

    @Test
    void stateAndGroupFilters() {
        String reading = link("Lectura");
        String betoId = api.createUser(admin, "beto");
        enrolStudent(betoId);
        String groupA = group("A", studentId);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);

        assertThat(names(participants(teacher, "?state=all"))).containsExactly("Usuario alumna", "Usuario beto");
        assertThat(names(participants(teacher, "?state=qualified"))).containsExactly("Usuario alumna");
        assertThat(names(participants(teacher, "?state=in-progress"))).containsExactly("Usuario beto");
        assertThat(names(participants(teacher, "?state=awaiting-endorsement"))).isEmpty();
        assertThat(names(participants(teacher, "?group=none"))).containsExactly("Usuario beto");
        assertThat(names(participants(teacher, "?group=" + groupA))).containsExactly("Usuario alumna");
        assertThat(names(participants(teacher, "?group=none&state=qualified"))).isEmpty();
        assertThat(participants(teacher, "?state=emitido")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(participants(teacher, "?group=paralelo")).hasStatus(422);
    }

    @Test
    void studentGets403() {
        assertThat(participants(student, "")).hasStatus(403);
        assertThat(participants(outsider, "")).hasStatus(403);
        assertThat(endorse(student, true, studentId)).hasStatus(403);
        assertThat(endorse(outsider, true, studentId)).hasStatus(403);
        assertThat(api.get(admin, "/api/tenant/courses/" + UUID.randomUUID() + "/certificate/participants")).hasStatus(404);
    }

    @Test
    void moreThan500Ids() {
        String[] ids = IntStream.range(0, 501).mapToObj(i -> UUID.randomUUID().toString()).toArray(String[]::new);
        assertThat(endorse(teacher, true, ids)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(endorse(teacher, true)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.put(teacher, certificate() + "/endorsements", "{\"userIds\":[\"%s\"]}".formatted(studentId))).hasStatus(422);
    }

    @Test
    void threeHundredStudentsInOneRequest() {
        List<String> items = new ArrayList<>();
        for (int i = 1; i <= 9; i++) items.add(link("Lectura " + i));
        items.add(assignment("Ensayo"));
        tenantSql(j -> {
            j.update("""
                    INSERT INTO app_user (id, tenant_id, username, email, status, display_name)
                    SELECT gen_random_uuid(), ?::uuid, 'masivo' || g, 'masivo' || g || '@x.test', 'ACTIVE', 'Masivo ' || lpad(g::text, 3, '0')
                      FROM generate_series(1, 299) g""", t.tenantId().toString());
            j.update("""
                    INSERT INTO enrollment (id, tenant_id, method_id, course_id, user_id, role_code, status, effective)
                    SELECT gen_random_uuid(), e.tenant_id, e.method_id, e.course_id, u.id, 'student', 'ACTIVE', true
                      FROM app_user u, (SELECT * FROM enrollment WHERE user_id = ?::uuid LIMIT 1) e
                     WHERE u.username LIKE 'masivo%'""", studentId);
            // la mitad completó las nueve lecturas
            j.update("""
                    INSERT INTO item_progress (tenant_id, user_id, item_id, course_id, completed_at, completed_by)
                    SELECT u.tenant_id, u.id, i.id, ?::uuid, now(), 'MANUAL'
                      FROM app_user u CROSS JOIN course_item i
                     WHERE u.username LIKE 'masivo%' AND right(u.username, 1) IN ('0', '2', '4', '6', '8')
                       AND i.id = ANY(?::uuid[]) AND i.kind = 'LINK'""", courseId, "{" + String.join(",", items) + "}");
        });
        assertThat(configure(teacher, settings(true, true, null, 70, true))).hasStatusOk();
        assertThat(participants(teacher, "")).hasStatusOk();                                   // en caliente

        clearInvocations(completionPort, gradesPort, attendancePort, groupsPort, enrollmentsPort, accountsPort);
        MvcTestResult r = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> participants(teacher, ""));
        assertThat(r).hasStatusOk();
        List<Map<String, Object>> rows = TenantApi.json(r, "$.rows");
        assertThat(rows).hasSize(300);
        assertThat(rows).allSatisfy(row -> assertThat(row.get("requiredTotal")).isEqualTo(10));
        // masivo2, masivo4, … masivo298
        assertThat(rows.stream().filter(row -> Integer.valueOf(9).equals(row.get("requiredDone")))).hasSize(149);

        // una llamada a cada puerta por petición, no una por estudiante
        verify(enrollmentsPort, times(1)).studentEnrolmentStates(eq(UUID.fromString(courseId)), any());
        verify(groupsPort, times(1)).isRestricted(any(), any());
        verify(groupsPort, times(1)).groupsByUser(any(), argThat(ids -> ids.size() == 300));
        verify(completionPort, times(1)).requiredLiveItems(any(), any());
        verify(completionPort, times(1)).completedItems(any(), argThat(ids -> ids.size() == 300));
        verify(attendancePort, times(1)).attendance(any(), argThat(ids -> ids.size() == 300));
        verify(gradesPort, times(1)).official(any(), argThat(ids -> ids.size() == 300), any());
        verify(gradesPort, times(1)).exemptActivityItems(any(), argThat((Collection<UUID> ids) -> ids.size() == 300));
        verify(accountsPort, times(1)).findAllById(anyCollection());
    }
}
