package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/** Órdenes en bloque: «Emitir a todos los que cumplen» y «Regenerar», procesadas por el trabajo con su progreso (spec frente C §6.1, §6.3). */
@Import(TemplateFlowTest.MemoryStorage.class)
class BulkOrderFlowTest extends CertificateFlowSupport {

    @MockitoSpyBean Assets assets;
    @Autowired CertificateJobs jobs;
    @Autowired DataSource dataSource;

    <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    MvcTestResult order(String token, String json) { return api.post(token, certificate() + "/orders", json); }

    String ordered(String token, String json) {
        MvcTestResult r = order(token, json);
        assertThat(r).hasStatus(202);
        return TenantApi.json(r, "$.orderId");
    }

    MvcTestResult progress(String token, String orderId) { return api.get(token, certificate() + "/orders/" + orderId); }

    int processOrders(int max) { return TenantContext.runAs(t.tenantId(), () -> jobs.processOrders(max)); }

    List<Map<String, Object>> certificates(String userId) {
        return sql(j -> j.queryForList("""
                SELECT id, type, status, code, issued_at, manual, issued_by, pdf_asset_id, snapshot::text AS snapshot, regenerated_by
                  FROM certificate WHERE user_id = ?::uuid ORDER BY issued_at""", userId));
    }

    long allCertificates() { return sql(j -> j.queryForObject("SELECT count(*) FROM certificate", Long.class)); }

    String student(String username) {
        String id = api.createUser(admin, username);
        enrol(id, "student", false);
        return id;
    }

    void complete(String username, String itemId) {
        assertThat(api.post(api.login(username, "ClaveUser123"), base() + "/items/" + itemId + "/progress/complete", "{}")).hasStatusOk();
    }

    String issueByHand(String userId, String type) {
        MvcTestResult r = api.post(teacher, certificate() + "/issue", "{\"userId\":\"%s\",\"type\":\"%s\",\"note\":null}".formatted(userId, type));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String group(String name, String... userIds) {
        var r = api.post(admin, base() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(api.post(admin, base() + "/groups/" + id + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}"))
                .hasStatusOk();
        return id;
    }

    @Test
    void issueQualifiedIssuesOnlyQualifiedWithoutAnyCertificate() {
        String reading = link("Lectura");
        String beto = student("beto");
        String carla = student("carla");
        String dani = student("dani");
        for (String person : List.of("alumna", "beto", "carla")) complete(person, reading);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        // beto ya tiene uno vigente; el de carla está revocado; dani no cumple
        issueByHand(beto, "PARTICIPATION");
        String revoked = issueByHand(carla, "PARTICIPATION");
        assertThat(api.post(admin, "/api/tenant/certificates/" + revoked + "/revoke", "{\"reason\":\"Error\"}")).hasStatus(204);

        String id = ordered(teacher, "{\"kind\":\"ISSUE_QUALIFIED\"}");
        assertThat(progress(teacher, id)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"PENDING","done":0,"failed":0,"total":1}""");
        assertThat(processOrders(50)).isEqualTo(1);

        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c)
                .containsEntry("type", "PARTICIPATION").containsEntry("status", "VALID").containsEntry("manual", false)
                .containsEntry("issued_by", UUID.fromString(teacherId)));
        assertThat(certificates(beto)).hasSize(1);
        assertThat(certificates(carla)).singleElement().satisfies(c -> assertThat(c).containsEntry("status", "REVOKED"));
        assertThat(certificates(dani)).isEmpty();
        assertThat(progress(teacher, id)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"DONE","done":1,"failed":0,"total":1}""");
        assertThat(this.<Long>sql(j -> j.queryForObject("SELECT count(*) FROM notification WHERE type = 'certificate.issued' AND user_id = ?::uuid",
                Long.class, studentId))).isEqualTo(1);
        // nada pendiente: otra vuelta no hace nada
        assertThat(processOrders(50)).isZero();
    }

    @Test
    void issueQualifiedByTypeAndSelection() {
        String reading = link("Lectura");
        String beto = student("beto");
        for (String person : List.of("alumna", "beto")) complete(person, reading);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();

        // la aprobación no está activa: nadie la cumple
        String none = ordered(teacher, "{\"kind\":\"ISSUE_QUALIFIED\",\"type\":\"APPROVAL\"}");
        assertThat(progress(teacher, none)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"DONE","done":0,"failed":0,"total":0}""");
        // solo los seleccionados
        ordered(teacher, "{\"kind\":\"ISSUE_QUALIFIED\",\"type\":\"PARTICIPATION\",\"userIds\":[\"%s\"]}".formatted(beto));
        processOrders(50);
        assertThat(certificates(beto)).hasSize(1);
        assertThat(certificates(studentId)).isEmpty();
    }

    @Test
    void regenerateKeepsCodes() {
        String beto = student("beto");
        String carla = student("carla");
        String first = issueByHand(studentId, "PARTICIPATION");
        issueByHand(beto, "PARTICIPATION");
        String revoked = issueByHand(carla, "PARTICIPATION");
        assertThat(api.post(admin, "/api/tenant/certificates/" + revoked + "/revoke", "{\"reason\":\"Error\"}")).hasStatus(204);
        Map<String, Object> before = certificates(studentId).getFirst();
        Map<String, Object> carlaBefore = certificates(carla).getFirst();
        assertThat(api.patch(admin, "/api/tenant/users/" + studentId, "{\"displayName\":\"Alumna Renombrada\"}")).hasStatusOk();

        String id = ordered(assistant, "{\"kind\":\"REGENERATE\"}");
        assertThat(progress(assistant, id)).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(2);
        processOrders(50);

        Map<String, Object> after = certificates(studentId).getFirst();
        assertThat(after.get("id")).isEqualTo(UUID.fromString(first));
        assertThat(after.get("code")).isEqualTo(before.get("code"));
        assertThat(after.get("issued_at")).isEqualTo(before.get("issued_at"));
        assertThat(after.get("pdf_asset_id")).isNotEqualTo(before.get("pdf_asset_id"));
        assertThat((String) after.get("snapshot")).contains("Alumna Renombrada");
        assertThat(after.get("regenerated_by")).isEqualTo(UUID.fromString(assistantId));
        assertThat(certificates(beto).getFirst().get("regenerated_by")).isEqualTo(UUID.fromString(assistantId));
        // el revocado no se toca
        assertThat(certificates(carla).getFirst()).isEqualTo(carlaBefore);
        assertThat(progress(assistant, id)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"DONE","done":2,"failed":0,"total":2}""");
        assertThat(allCertificates()).isEqualTo(3);
    }

    /** Ruling 14: un docente restringido a sus paralelos solo alcanza a sus estudiantes, también en bloque. */
    @Test
    void restrictedTeacherOrderOnlyHisStudents() {
        String reading = link("Lectura");
        String b1 = student("alumnob");
        for (String person : List.of("alumna", "alumnob")) complete(person, reading);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        group("A", studentId, assistantId);
        group("B", b1);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();

        String other = ordered(assistant, "{\"kind\":\"ISSUE_QUALIFIED\",\"userIds\":[\"%s\"]}".formatted(b1));
        assertThat(progress(assistant, other)).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(0);
        String mine = ordered(assistant, "{\"kind\":\"ISSUE_QUALIFIED\"}");
        assertThat(progress(assistant, mine)).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(1);
        processOrders(50);
        assertThat(certificates(studentId)).hasSize(1);
        assertThat(certificates(b1)).isEmpty();

        // regenerar en bloque tampoco alcanza a los de otro paralelo
        issueByHand(b1, "PARTICIPATION");
        String regen = ordered(assistant, "{\"kind\":\"REGENERATE\"}");
        assertThat(progress(assistant, regen)).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(1);
    }

    @Test
    void orderProgressIsReported() {
        String reading = link("Lectura");
        student("persona1");
        student("persona2");
        complete("alumna", reading);
        complete("persona1", reading);
        complete("persona2", reading);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        String id = ordered(teacher, "{\"kind\":\"ISSUE_QUALIFIED\"}");
        assertThat(progress(teacher, id)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"PENDING","done":0,"failed":0,"total":3}""");

        // el primer PDF no se puede guardar: cuenta como fallido y la orden sigue
        doThrow(new IllegalStateException("almacén caído")).doCallRealMethod().when(assets).store(any(byte[].class), any(ImportRequest.class));
        assertThat(processOrders(2)).isEqualTo(2);
        assertThat(progress(teacher, id)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"RUNNING","done":1,"failed":1,"total":3}""");
        assertThat(processOrders(50)).isEqualTo(1);
        assertThat(progress(teacher, id)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"status":"DONE","done":2,"failed":1,"total":3}""");
        assertThat(allCertificates()).isEqualTo(2);
    }

    @Test
    void orderChecksWhoAndWhat() {
        assertThat(order(student, "{\"kind\":\"ISSUE_QUALIFIED\"}")).hasStatus(403);
        assertThat(order(teacher, "{\"kind\":\"EVERYTHING\"}")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(order(teacher, "{\"kind\":null}")).hasStatus(422);
        assertThat(order(teacher, "{\"kind\":\"REGENERATE\",\"type\":\"HONOR\"}")).hasStatus(422);
        String tooMany = IntStream.range(0, 501).mapToObj(i -> "\"" + UUID.randomUUID() + "\"").collect(Collectors.joining(","));
        assertThat(order(teacher, "{\"kind\":\"ISSUE_QUALIFIED\",\"userIds\":[" + tooMany + "]}")).hasStatus(422);

        String id = ordered(teacher, "{\"kind\":\"REGENERATE\"}");
        assertThat(progress(student, id)).hasStatus(403);
        assertThat(progress(teacher, UUID.randomUUID().toString())).hasStatus(404);
        // la orden es de este curso: por otro curso no se ve
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CER2\",\"fullName\":\"Otro\"}"), "$.id");
        assertThat(api.get(admin, "/api/tenant/courses/" + otherCourse + "/certificate/orders/" + id)).hasStatus(404);
    }
}
