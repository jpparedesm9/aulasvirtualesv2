package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/** Emitir a mano, regenerar y revocar: PDF guardado, foto congelada, aviso, permisos y casos límite (spec frente C §6, §8.4, §10). */
@Import(TemplateFlowTest.MemoryStorage.class)
class IssuanceFlowTest extends CertificateFlowSupport {

    static final String CODE = "^[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}$";

    @Autowired DataSource dataSource;
    @Autowired Assets assets;
    @Autowired IssuanceService issuance;

    MvcTestResult issue(String token, String userId, String type, String note) {
        return api.post(token, certificate() + "/issue", "{\"userId\":\"%s\",\"type\":\"%s\",\"note\":%s}"
                .formatted(userId, type, note == null ? "null" : "\"" + note + "\""));
    }

    String issued(String token, String userId, String type) {
        MvcTestResult r = issue(token, userId, type, null);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    MvcTestResult regenerate(String token, String id) {
        return api.post(token, certificate() + "/certificates/" + id + "/regenerate", "{}");
    }

    MvcTestResult revoke(String token, String id, String reason) {
        return api.post(token, "/api/tenant/certificates/" + id + "/revoke", "{\"reason\":%s}"
                .formatted(reason == null ? "null" : "\"" + reason + "\""));
    }

    <T> T tenantSql(UUID tenant, Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            return work.apply(jdbc);
        });
    }

    <T> T sql(Function<JdbcTemplate, T> work) { return tenantSql(t.tenantId(), work); }

    /** La fila del certificado; {@code snapshot} en JSON compacto ({@code jsonb::text} pone un espacio tras cada {@code :}). */
    Map<String, Object> row(String id) {
        Map<String, Object> row = new java.util.HashMap<>(sql(j -> j.queryForMap("""
                SELECT course_id, user_id, type, code, status, issued_at, issued_by, manual, manual_note, snapshot::text AS snapshot,
                       pdf_asset_id, regenerated_at, regenerated_by, revoked_at, revoked_by, revoke_reason
                  FROM certificate WHERE id = ?::uuid""", id)));
        row.computeIfPresent("snapshot", (k, v) -> v.toString().replace("\": ", "\":"));
        return row;
    }

    long certificatePdfs() {
        return sql(j -> j.queryForObject("SELECT count(*) FROM asset WHERE purpose = 'CERTIFICATE'", Long.class));
    }

    boolean assetExists(Object id) {
        return sql(j -> j.queryForObject("SELECT EXISTS (SELECT 1 FROM asset WHERE id = ?::uuid)", Boolean.class, id.toString()));
    }

    long issuedNotices(String userId) {
        return sql(j -> j.queryForObject("SELECT count(*) FROM notification WHERE user_id = ?::uuid AND type = 'certificate.issued'",
                Long.class, userId));
    }

    byte[] pdf(Object assetId) {
        return TenantContext.runAs(t.tenantId(), () -> {
            try (InputStream in = assets.open(UUID.fromString(assetId.toString()))) {
                return in.readAllBytes();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    static String text(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    void closePeriod() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre 2026\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    String group(String name, String... userIds) {
        var r = api.post(admin, base() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(api.post(admin, base() + "/groups/" + id + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}"))
                .hasStatusOk();
        return id;
    }

    String student(String username) {
        String id = api.createUser(admin, username);
        enrol(id, "student", false);
        return id;
    }

    /** Plantilla por defecto de la institución con el estilo y los datos encendidos que se pidan. */
    String defaultTemplate(String name, String style, boolean showPeriod) {
        var r = api.post(admin, TemplateFlowTest.BASE, TemplateFlowTest.input(name, style, "")
                .replace("\"isDefault\":false", "\"isDefault\":true").replace("\"showPeriod\":false", "\"showPeriod\":" + showPeriod));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    @Test
    void manualIssueCreatesPdfAndNotifies() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(api.patch(admin, "/api/tenant/users/" + studentId, "{\"nationalId\":\"1712345678\"}")).hasStatusOk();

        MvcTestResult r = issue(teacher, studentId, "PARTICIPATION", "Completó el curso presencial");
        assertThat(r).hasStatus(201);
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("VALID");
        assertThat(r).bodyJson().extractingPath("$.issuedAt").isNotNull();
        String id = TenantApi.json(r, "$.id");
        String code = TenantApi.json(r, "$.code");
        assertThat(code).matches(CODE);

        Map<String, Object> row = row(id);
        assertThat(row).containsEntry("status", "VALID").containsEntry("type", "PARTICIPATION").containsEntry("code", code)
                .containsEntry("manual", true).containsEntry("manual_note", "Completó el curso presencial")
                .containsEntry("course_id", UUID.fromString(courseId)).containsEntry("user_id", UUID.fromString(studentId))
                .containsEntry("issued_by", UUID.fromString(teacherId));
        assertThat(row.get("pdf_asset_id")).isNotNull();
        String snapshot = (String) row.get("snapshot");
        assertThat(snapshot).contains("\"participantName\":\"Usuario alumna\"", "\"courseName\":\"Certificado 1\"", "\"code\":\"" + code + "\"",
                "\"type\":\"PARTICIPATION\"", "\"style\":\"CLASSIC\"", "\"verificationUrl\":\"https://")
                // la cédula está apagada en la plantilla implícita: no se imprime ni se guarda
                .doesNotContain("1712345678");
        assertThat(this.<Map<String, Object>>sql(j -> j.queryForMap("SELECT purpose, visibility, content_type, status FROM asset WHERE id = ?",
                row.get("pdf_asset_id")))).containsEntry("purpose", "CERTIFICATE").containsEntry("visibility", "PRIVATE")
                .containsEntry("content_type", "application/pdf").containsEntry("status", "READY");
        String printed = text(pdf(row.get("pdf_asset_id")));
        assertThat(printed).contains("Usuario alumna", "Certificado 1", code);

        // aviso en la campana y por correo, con el tipo traducido y el enlace a «Mis certificados»
        var bell = api.get(student, "/api/tenant/notifications");
        assertThat(TenantApi.<List<Object>>json(bell, "$.items[?(@.type=='certificate.issued')].link")).containsExactly("/profile/certificates");
        assertThat(TenantApi.<List<Object>>json(bell, "$.items[?(@.type=='certificate.issued')].title")).singleElement().asString()
                .contains("participación");
        assertThat(this.<Long>sql(j -> j.queryForObject("""
                SELECT count(*) FROM notification WHERE user_id = ?::uuid AND type = 'certificate.issued' AND email_requested_at IS NOT NULL
                   AND params::text LIKE '%Certificado 1%'""", Long.class, studentId))).isEqualTo(1);
    }

    @Test
    void manualIssueChecksWhoAndWhat() {
        // sin certificate:issue (estudiante) ⇒ 403; alguien que no es estudiante del curso o no existe ⇒ 404
        assertThat(issue(student, studentId, "PARTICIPATION", null)).hasStatus(403);
        assertThat(issue(teacher, outsiderId, "PARTICIPATION", null)).hasStatus(404);
        assertThat(issue(teacher, teacherId, "PARTICIPATION", null)).hasStatus(404);
        assertThat(issue(teacher, UUID.randomUUID().toString(), "PARTICIPATION", null)).hasStatus(404);
        // tipo desconocido o nota demasiado larga ⇒ 422
        assertThat(issue(teacher, studentId, "HONOR", null)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(issue(teacher, studentId, "PARTICIPATION", "x".repeat(501))).hasStatus(422);
        // a mano se emite aunque el curso no tenga el tipo activo ni la persona cumpla; el «Profesor sin edición» también puede
        assertThat(issue(assistant, studentId, "APPROVAL", null)).hasStatus(201);
        assertThat(certificatePdfs()).isEqualTo(1);
    }

    @Test
    void secondValidIs409() {
        String first = issued(teacher, studentId, "PARTICIPATION");
        assertThat(issue(teacher, studentId, "PARTICIPATION", null)).hasStatus(409).bodyJson().extractingPath("$.code")
                .isEqualTo("CERTIFICATE_ALREADY_ISSUED");
        assertThat(certificatePdfs()).isEqualTo(1);
        // los tipos son independientes
        issued(teacher, studentId, "APPROVAL");
        // revocado, se puede volver a emitir: código nuevo
        assertThat(revoke(admin, first, "Error en el nombre")).hasStatus(204);
        String again = issued(teacher, studentId, "PARTICIPATION");
        assertThat(row(again).get("code")).isNotEqualTo(row(first).get("code"));
        assertThat(issuedNotices(studentId)).isEqualTo(3);
    }

    @Test
    void snapshotIsFrozen() {
        String template = defaultTemplate("Institucional", "MODERN", false);
        String id = issued(teacher, studentId, "PARTICIPATION");
        Map<String, Object> before = row(id);
        byte[] pdfBefore = pdf(before.get("pdf_asset_id"));
        assertThat((String) before.get("snapshot")).contains("\"style\":\"MODERN\"");

        // cambiar la plantilla y el nombre de la persona no toca lo emitido
        assertThat(api.put(admin, TemplateFlowTest.BASE + "/" + template, TemplateFlowTest.input("Institucional", "BAND", "")
                .replace("\"isDefault\":false", "\"isDefault\":true").replace("#1e3a5f", "#aa0000"))).hasStatusOk();
        assertThat(api.patch(admin, "/api/tenant/users/" + studentId, "{\"displayName\":\"Alumna Renombrada\"}")).hasStatusOk();
        Map<String, Object> unchanged = row(id);
        assertThat(unchanged.get("snapshot")).isEqualTo(before.get("snapshot"));
        assertThat(unchanged.get("pdf_asset_id")).isEqualTo(before.get("pdf_asset_id"));
        assertThat(pdf(unchanged.get("pdf_asset_id"))).isEqualTo(pdfBefore);

        // regenerar sí: mismo código y fecha, datos y plantilla actuales, PDF nuevo y el anterior borrado
        MvcTestResult r = regenerate(teacher, id);
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo(before.get("code"));
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("VALID");
        Map<String, Object> after = row(id);
        assertThat(after.get("code")).isEqualTo(before.get("code"));
        assertThat(after.get("issued_at")).isEqualTo(before.get("issued_at"));
        assertThat(after.get("issued_by")).isEqualTo(before.get("issued_by"));
        assertThat(after.get("regenerated_by")).isEqualTo(UUID.fromString(teacherId));
        assertThat(after.get("regenerated_at")).isNotNull();
        assertThat((String) after.get("snapshot")).contains("\"participantName\":\"Alumna Renombrada\"", "\"style\":\"BAND\"",
                "\"accentColor\":\"#aa0000\"");
        assertThat(after.get("pdf_asset_id")).isNotEqualTo(before.get("pdf_asset_id"));
        assertThat(assetExists(before.get("pdf_asset_id"))).isFalse();
        assertThat(text(pdf(after.get("pdf_asset_id")))).contains("Alumna Renombrada", (String) before.get("code"));
        assertThat(certificatePdfs()).isEqualTo(1);
        // regenerar no avisa
        assertThat(issuedNotices(studentId)).isEqualTo(1);
        // un certificado de otro curso (o inexistente) no se regenera por esta ruta
        assertThat(regenerate(teacher, UUID.randomUUID().toString())).hasStatus(404);
        assertThat(regenerate(student, id)).hasStatus(403);
    }

    @Test
    void revokeKeepsRecordAndPdf() {
        String id = issued(teacher, studentId, "PARTICIPATION");
        Object pdf = row(id).get("pdf_asset_id");

        assertThat(revoke(admin, id, "")).hasStatus(422);
        assertThat(revoke(admin, id, null)).hasStatus(422);
        assertThat(revoke(admin, id, "x".repeat(501))).hasStatus(422);
        assertThat(revoke(admin, UUID.randomUUID().toString(), "Motivo")).hasStatus(404);
        assertThat(revoke(admin, id, "Emitido por error")).hasStatus(204);

        Map<String, Object> row = row(id);
        assertThat(row).containsEntry("status", "REVOKED").containsEntry("revoke_reason", "Emitido por error")
                .containsEntry("revoked_by", t.adminUserId()).containsEntry("pdf_asset_id", pdf);
        assertThat(row.get("revoked_at")).isNotNull();
        assertThat(assetExists(pdf)).isTrue();
        // revocar no se deshace ni se repite; un revocado no se regenera; revocar no avisa
        assertThat(revoke(admin, id, "Otra vez")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_REVOKED");
        assertThat(regenerate(teacher, id)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_REVOKED");
        assertThat(row(id).get("revoke_reason")).isEqualTo("Emitido por error");
        assertThat(issuedNotices(studentId)).isEqualTo(1);
    }

    @Test
    void revokeNeedsManage() {
        String id = issued(teacher, studentId, "PARTICIPATION");
        assertThat(revoke(teacher, id, "Motivo")).hasStatus(403);
        assertThat(revoke(assistant, id, "Motivo")).hasStatus(403);
        assertThat(revoke(student, id, "Motivo")).hasStatus(403);
        assertThat(row(id)).containsEntry("status", "VALID");
    }

    /** Ruling 14: un docente restringido solo emite y regenera a sus estudiantes, aunque el otro sea además «Profesor» del curso. */
    @Test
    void restrictedTeacherCannotIssueOtherGroup() {
        String b1 = student("alumnob");
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Docentes\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatusOk();
        assertThat(api.post(admin, base() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"teacher\"}".formatted(cohort)))
                .hasStatus(201);
        group("A", studentId, assistantId);
        group("B", b1);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();

        assertThat(issue(assistant, b1, "PARTICIPATION", null)).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
        assertThat(certificatePdfs()).isZero();
        issued(assistant, studentId, "PARTICIPATION");
        // quien no está restringido sí le emite; el restringido no lo regenera
        String other = issued(teacher, b1, "PARTICIPATION");
        assertThat(regenerate(assistant, other)).hasStatus(404);
        assertThat(regenerate(teacher, other)).hasStatusOk();
    }

    @Test
    void endorsementRetractLocked() {
        String betoId = student("beto");
        assertThat(configure(teacher, settings(true, false, null, 70, true))).hasStatusOk();
        assertThat(api.put(teacher, certificate() + "/endorsements",
                "{\"userIds\":[\"%s\",\"%s\"],\"endorsed\":true}".formatted(studentId, betoId))).hasStatusOk();
        String id = issued(teacher, studentId, "PARTICIPATION");

        // todo o nada: con un certificado vigente el visto bueno ya no se retira
        assertThat(api.put(teacher, certificate() + "/endorsements",
                "{\"userIds\":[\"%s\",\"%s\"],\"endorsed\":false}".formatted(betoId, studentId))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_ENDORSEMENT_LOCKED");
        assertThat(this.<Long>sql(j -> j.queryForObject("SELECT count(*) FROM certificate_endorsement", Long.class))).isEqualTo(2);
        assertThat(api.put(teacher, certificate() + "/endorsements", "{\"userIds\":[\"%s\"],\"endorsed\":false}".formatted(betoId)))
                .hasStatusOk().bodyJson().extractingPath("$.changed").isEqualTo(1);
        // revocado, deja de bloquear
        assertThat(revoke(admin, id, "Error")).hasStatus(204);
        assertThat(api.put(teacher, certificate() + "/endorsements", "{\"userIds\":[\"%s\"],\"endorsed\":false}".formatted(studentId)))
                .hasStatusOk().bodyJson().extractingPath("$.changed").isEqualTo(1);
    }

    @Test
    void endorsementRetractIsFreeWhenTheCourseDoesNotRequireIt() {
        assertThat(configure(teacher, settings(true, false, null, 70, true))).hasStatusOk();
        assertThat(api.put(teacher, certificate() + "/endorsements", "{\"userIds\":[\"%s\"],\"endorsed\":true}".formatted(studentId)))
                .hasStatusOk();
        issued(teacher, studentId, "PARTICIPATION");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(api.put(teacher, certificate() + "/endorsements", "{\"userIds\":[\"%s\"],\"endorsed\":false}".formatted(studentId)))
                .hasStatusOk().bodyJson().extractingPath("$.changed").isEqualTo(1);
    }

    @Test
    void closedPeriodStillIssues() {
        defaultTemplate("Con periodo", "SOBER", true);
        closePeriod();
        String id = issued(teacher, studentId, "PARTICIPATION");
        assertThat((String) row(id).get("snapshot")).contains("\"periodName\":\"Cierre 2026\"");
        assertThat(text(pdf(row(id).get("pdf_asset_id")))).contains("Cierre 2026");
        assertThat(regenerate(teacher, id)).hasStatusOk();
        assertThat(revoke(admin, id, "Fin")).hasStatus(204);
    }

    /**
     * Ruling 5: todas las fechas impresas van en la zona de la plataforma ({@code America/Guayaquil}), no en la del perfil. Un curso que
     * termina a las 23:30 de Guayaquil (04:30 UTC del día siguiente) y una emisión a las 21:00 de Guayaquil imprimen el día local, igual
     * para una persona con zona UTC (la de por defecto) que para otra en Europe/Madrid.
     */
    @Test
    void printedDatesUseThePlatformZoneNotTheProfileOne() {
        assertThat(api.patch(admin, base(), "{\"startAt\":\"2026-11-10T13:00:00Z\",\"endAt\":\"2026-11-21T04:30:00Z\"}")).hasStatusOk();
        String madridId = student("madrid");
        assertThat(api.patch(admin, "/api/tenant/users/" + madridId, "{\"timezone\":\"Europe/Madrid\"}")).hasStatusOk();
        assertThat(this.<String>sql(j -> j.queryForObject("SELECT timezone FROM app_user WHERE id = ?::uuid", String.class, studentId))).isEqualTo("UTC");
        doReturn(Instant.parse("2026-11-21T02:00:00Z")).when(clock).now();   // 21:00 del 20 en Guayaquil

        for (String person : List.of(studentId, madridId)) {
            String snapshot = (String) row(issued(teacher, person, "PARTICIPATION")).get("snapshot");
            assertThat(snapshot).contains("\"startDate\":\"2026-11-10\"", "\"endDate\":\"2026-11-20\"", "\"issuedOn\":\"2026-11-20\"");
        }
    }

    @Test
    void deletedCourseKeepsCertificates() {
        String id = issued(teacher, studentId, "PARTICIPATION");
        Object pdf = row(id).get("pdf_asset_id");
        assertThat(api.delete(admin, base())).hasStatus(204);

        Map<String, Object> row = row(id);
        assertThat(row.get("course_id")).isNull();
        assertThat(row).containsEntry("status", "VALID").containsEntry("pdf_asset_id", pdf);
        assertThat((String) row.get("snapshot")).contains("\"courseName\":\"Certificado 1\"");
        assertThat(assetExists(pdf)).isTrue();
        // sigue pudiéndose revocar
        assertThat(revoke(admin, id, "Curso cerrado")).hasStatus(204);
    }

    /** Un código que ya existe en otra institución (invisible por la RLS) no aborta la emisión: se reintenta con otro. */
    @Test
    void codeCollisionWithAnotherInstitutionRetries() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("cert-other");
        String taken = "AAAA-BBBB-CCCC";
        tenantSql(other.tenantId(), j -> j.update("""
                INSERT INTO certificate (id, tenant_id, type, code, status, issued_at, manual, snapshot)
                VALUES (?, ?, 'PARTICIPATION', ?, 'VALID', now(), true, '{}')""", UUID.randomUUID(), other.tenantId(), taken));
        doReturn(taken).doCallRealMethod().when(codes).next();

        String id = issued(teacher, studentId, "PARTICIPATION");
        assertThat((String) row(id).get("code")).matches(CODE).isNotEqualTo(taken);
        // el PDF del intento fallido no queda suelto
        assertThat(certificatePdfs()).isEqualTo(1);
    }

    @Test
    void givesUpAfterFiveCollisionsWithoutLeavingAnything() {
        String taken = "DDDD-EEEE-FFFF";
        String first = issued(teacher, studentId, "APPROVAL");
        sql(j -> j.update("UPDATE certificate SET code = ? WHERE id = ?::uuid", taken, first));
        doReturn(taken).when(codes).next();

        assertThat(issue(teacher, studentId, "PARTICIPATION", null)).hasStatus(500);
        assertThat(this.<Long>sql(j -> j.queryForObject("SELECT count(*) FROM certificate", Long.class))).isEqualTo(1);
        assertThat(certificatePdfs()).isEqualTo(1);
    }

    /** Ruling 3: si la fila no se puede insertar después de guardar el PDF, el PDF se borra y el error se propaga. */
    @Test
    void failureAfterStoringDeletesThePdf() {
        UUID course = UUID.fromString(courseId);
        UUID user = UUID.fromString(studentId);
        // la nota interna de más de 500 caracteres la rechaza la base de datos al insertar (la API la corta antes con 422)
        assertThatThrownBy(() -> TenantContext.runAs(t.tenantId(),
                () -> issuance.issue(course, user, CertificateType.PARTICIPATION, true, "x".repeat(501), UUID.fromString(teacherId))))
                .isInstanceOf(RuntimeException.class);
        assertThat(this.<Long>sql(j -> j.queryForObject("SELECT count(*) FROM certificate", Long.class))).isZero();
        assertThat(certificatePdfs()).isZero();
        assertThat(issuedNotices(studentId)).isZero();
    }

    /** La emisión automática (sin persona que la provoque) no necesita usuario autenticado: solo la institución del contexto. */
    @Test
    void automaticIssueRunsWithoutAPrincipal() {
        UUID course = UUID.fromString(courseId);
        UUID user = UUID.fromString(studentId);
        IssuedRef ref = TenantContext.runAs(t.tenantId(), () -> issuance.issue(course, user, CertificateType.PARTICIPATION, false, null, null));
        assertThat(ref.code()).matches(CODE);
        assertThat(ref.status()).isEqualTo("VALID");
        assertThat(row(ref.id().toString())).containsEntry("manual", false).containsEntry("issued_by", null);
        assertThat(issuedNotices(studentId)).isEqualTo(1);
    }
}
