package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Lecturas de lo emitido (spec frente C §6.5, §8): lo emitido en la lista de participantes y en «Tu certificado», «Mis certificados»,
 * la lista de la institución con su búsqueda y el PDF con sus reglas de acceso.
 */
@Import(TemplateFlowTest.MemoryStorage.class)
class CertificateReadsFlowTest extends CertificateFlowSupport {

    String issue(String token, String userId, String type) {
        MvcTestResult r = api.post(token, certificate() + "/issue", "{\"userId\":\"%s\",\"type\":\"%s\",\"note\":null}".formatted(userId, type));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    void revoke(String id) {
        assertThat(api.post(admin, "/api/tenant/certificates/" + id + "/revoke", "{\"reason\":\"Error de carga\"}")).hasStatus(204);
    }

    String student(String username) {
        String id = api.createUser(admin, username);
        enrol(id, "student", false);
        return id;
    }

    String group(String name, String... userIds) {
        var r = api.post(admin, base() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(api.post(admin, base() + "/groups/" + id + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}"))
                .hasStatusOk();
        return id;
    }

    /** Un campo de un renglón de la lista de la institución. */
    Object item(String id, String field) {
        net.minidev.json.JSONArray found = TenantApi.json(api.get(admin, "/api/tenant/certificates?size=100"),
                "$.items[?(@.id=='" + id + "')]." + field);
        return found.isEmpty() ? null : found.get(0);
    }

    String code(String id) { return (String) item(id, "code"); }

    @Test
    void rowAndMeCarryTheIssuedRefs() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson()
                .extractingPath("$.rows[0].participationCertificate").isNull();

        String first = issue(teacher, studentId, "PARTICIPATION");
        String approval = issue(teacher, studentId, "APPROVAL");
        revoke(approval);

        var row = assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson();
        row.extractingPath("$.rows[0].participationCertificate.id").isEqualTo(first);
        row.extractingPath("$.rows[0].participationCertificate.status").isEqualTo("VALID");
        row.extractingPath("$.rows[0].participationCertificate.code").asString().matches(IssuanceFlowTest.CODE);
        row.extractingPath("$.rows[0].participationCertificate.issuedAt").isNotNull();
        row.extractingPath("$.rows[0].approvalCertificate.id").isEqualTo(approval);
        row.extractingPath("$.rows[0].approvalCertificate.status").isEqualTo("REVOKED");

        var me = assertThat(api.get(student, certificate() + "/me")).hasStatusOk().bodyJson();
        me.extractingPath("$.participationCertificate.id").isEqualTo(first);
        me.extractingPath("$.approvalCertificate.status").isEqualTo("REVOKED");

        // revocado el vigente y emitido otro: gana el vigente más reciente; con uno vigente y otro revocado, el vigente
        revoke(first);
        String second = issue(teacher, studentId, "PARTICIPATION");
        assertThat(api.get(student, certificate() + "/me")).hasStatusOk().bodyJson()
                .extractingPath("$.participationCertificate.id").isEqualTo(second);
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson()
                .extractingPath("$.rows[0].participationCertificate.status").isEqualTo("VALID");
    }

    @Test
    void myCertificatesListsMine() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        String other = student("alumnob");
        String a = issue(teacher, studentId, "PARTICIPATION");
        String b = issue(teacher, studentId, "APPROVAL");
        issue(teacher, other, "PARTICIPATION");
        revoke(b);

        var mine = assertThat(api.get(student, "/api/tenant/me/certificates")).hasStatusOk().bodyJson();
        mine.extractingPath("$.length()").isEqualTo(2);
        mine.extractingPath("$[0].id").isEqualTo(b);   // la más reciente primero
        mine.extractingPath("$[0].status").isEqualTo("REVOKED");
        mine.extractingPath("$[0].type").isEqualTo("APPROVAL");
        mine.extractingPath("$[1].id").isEqualTo(a);
        mine.extractingPath("$[1].status").isEqualTo("VALID");
        mine.extractingPath("$[1].courseName").isEqualTo("Certificado 1");
        mine.extractingPath("$[1].issuedAt").isNotNull();
        mine.extractingPath("$[1].verificationUrl").asString().endsWith("/verificar/" + code(a));
        assertThat(api.get(outsider, "/api/tenant/me/certificates")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.get(null, "/api/tenant/me/certificates")).hasStatus(401);
    }

    @Test
    void listsCarryTheDayPrintedInThePlatformZone() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        doReturn(Instant.parse("2026-12-01T03:00:00Z")).when(clock).now();   // 22:00 del 30 de noviembre en Guayaquil
        String id = issue(teacher, studentId, "PARTICIPATION");
        revoke(id);   // la revocación toma la hora real

        assertThat(api.get(student, "/api/tenant/me/certificates")).hasStatusOk().bodyJson()
                .extractingPath("$[0].issuedOn").isEqualTo("2026-11-30");
        assertThat(item(id, "issuedOn")).isEqualTo("2026-11-30");
        assertThat(item(id, "revokedOn")).isEqualTo(java.time.LocalDate.ofInstant(Instant.parse((String) item(id, "revokedAt")),
                java.time.ZoneId.of("America/Guayaquil")).toString());
    }

    @Test
    void institutionListSearchesAndPages() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        String other = student("zoe");
        String a = issue(teacher, studentId, "PARTICIPATION");
        String b = issue(teacher, studentId, "APPROVAL");
        String c = issue(teacher, other, "PARTICIPATION");
        revoke(b);

        var all = assertThat(api.get(admin, "/api/tenant/certificates")).hasStatusOk().bodyJson();
        all.extractingPath("$.total").isEqualTo(3);
        all.extractingPath("$.items.length()").isEqualTo(3);
        all.extractingPath("$.items[0].id").isEqualTo(c);   // la más reciente primero
        assertThat(item(b, "status")).isEqualTo("REVOKED");
        assertThat(item(b, "revokedAt")).isNotNull();
        assertThat(item(a, "manual")).isEqualTo(true);
        assertThat(item(a, "courseName")).isEqualTo("Certificado 1");
        assertThat(item(a, "type")).isEqualTo("PARTICIPATION");

        // por código, con y sin guiones, en minúsculas y entero o parcial
        String code = code(c);
        for (String typed : List.of(code, code.toLowerCase(), code.replace("-", ""), code.replace("-", " ").toLowerCase(),
                code.substring(0, 6).replace("-", ""))) {
            MvcTestResult found = api.get(admin, "/api/tenant/certificates?q=" + typed);
            assertThat((Object) TenantApi.json(found, "$.total")).as("buscando «%s»", typed).isEqualTo(1);
            assertThat((Object) TenantApi.json(found, "$.items[0].id")).isEqualTo(c);
        }
        assertThat(api.get(admin, "/api/tenant/certificates?q=" + code.replace("-", "")))
                .hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(1);

        // por nombre de quien lo recibe y por curso
        assertThat(api.get(admin, "/api/tenant/certificates?q=zoe")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(1);
        assertThat(api.get(admin, "/api/tenant/certificates?q=ALUMNA")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(2);
        assertThat(api.get(admin, "/api/tenant/certificates?q=certificado 1")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(3);
        assertThat(api.get(admin, "/api/tenant/certificates?q=nadie")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(0);
        // los comodines de LIKE se buscan como texto
        assertThat(api.get(admin, "/api/tenant/certificates?q=%")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(0);

        // por estado, curso y fechas
        assertThat(api.get(admin, "/api/tenant/certificates?status=REVOKED")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(1);
        assertThat(api.get(admin, "/api/tenant/certificates?status=VALID")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(2);
        assertThat(api.get(admin, "/api/tenant/certificates?courseId=" + courseId)).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(3);
        assertThat(api.get(admin, "/api/tenant/certificates?courseId=" + java.util.UUID.randomUUID())).hasStatusOk().bodyJson()
                .extractingPath("$.total").isEqualTo(0);
        String today = java.time.LocalDate.now(java.time.ZoneId.of("America/Guayaquil")).toString();
        assertThat(api.get(admin, "/api/tenant/certificates?from=" + today + "&to=" + today)).hasStatusOk().bodyJson()
                .extractingPath("$.total").isEqualTo(3);
        assertThat(api.get(admin, "/api/tenant/certificates?to=2020-01-01")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(0);
        assertThat(api.get(admin, "/api/tenant/certificates?from=2999-01-01")).hasStatusOk().bodyJson().extractingPath("$.total").isEqualTo(0);

        // paginación (de 0 en 0): el total no cambia, size se acota a 100
        var first = assertThat(api.get(admin, "/api/tenant/certificates?page=0&size=2")).hasStatusOk().bodyJson();
        first.extractingPath("$.total").isEqualTo(3);
        first.extractingPath("$.items.length()").isEqualTo(2);
        var second = assertThat(api.get(admin, "/api/tenant/certificates?page=1&size=2")).hasStatusOk().bodyJson();
        second.extractingPath("$.total").isEqualTo(3);
        second.extractingPath("$.items.length()").isEqualTo(1);
        assertThat(api.get(admin, "/api/tenant/certificates?size=100000")).hasStatusOk().bodyJson().extractingPath("$.items.length()").isEqualTo(3);

        // valores inválidos ⇒ 422; sin certificate:manage ⇒ 403
        for (String bad : List.of("status=OTRO", "courseId=x", "from=ayer", "to=2020-13-45")) {
            assertThat(api.get(admin, "/api/tenant/certificates?" + bad)).hasStatus(422);
        }
        assertThat(api.get(teacher, "/api/tenant/certificates")).hasStatus(403);
        assertThat(api.get(student, "/api/tenant/certificates")).hasStatus(403);
    }

    @Test
    void pdfAccessRules() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        String b1 = student("alumnob");
        String otherStudent = api.login("alumnob", "ClaveUser123");
        group("A", studentId, assistantId);
        group("B", b1);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String mine = issue(teacher, studentId, "PARTICIPATION");
        String theirs = issue(teacher, b1, "PARTICIPATION");

        MvcTestResult own = api.get(student, "/api/tenant/certificates/" + mine + "/pdf");
        assertThat(own).hasStatus(302);
        assertThat(own.getResponse().getHeader("Location")).startsWith("memory://get/");
        assertThat(api.get(teacher, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(302);
        assertThat(api.get(admin, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(302);
        assertThat(api.get(assistant, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(302);   // su paralelo

        // otro alumno, quien no tiene nada que ver y un docente restringido a otro paralelo: 404, sin delatar que existe
        assertThat(api.get(otherStudent, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(404);
        assertThat(api.get(outsider, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(404);
        assertThat(api.get(assistant, "/api/tenant/certificates/" + theirs + "/pdf")).hasStatus(404);
        assertThat(api.get(teacher, "/api/tenant/certificates/" + theirs + "/pdf")).hasStatus(302);
        assertThat(api.get(student, "/api/tenant/certificates/" + java.util.UUID.randomUUID() + "/pdf")).hasStatus(404);

        // revocado: el participante recibe 409; quien gestiona sigue viendo el PDF (se conserva)
        revoke(mine);
        MvcTestResult revoked = api.get(student, "/api/tenant/certificates/" + mine + "/pdf");
        assertThat(revoked).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_REVOKED");
        assertThat(api.get(teacher, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(302);
        assertThat(api.get(admin, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(302);
        assertThat(api.get(null, "/api/tenant/certificates/" + mine + "/pdf")).hasStatus(401);
    }
}
