package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest.Visibility;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateService.ResolvedTemplate;
import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateStyle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/** Plantillas de la institución: CRUD, una sola por defecto, imágenes PNG/JPEG públicas, vista previa y elección por curso. */
@Import(TemplateFlowTest.MemoryStorage.class)
class TemplateFlowTest extends CertificateFlowSupport {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String BASE = "/api/tenant/certificate-templates";

    @MockitoSpyBean Assets assets;
    @Autowired TemplateService templates;
    @Autowired DataSource dataSource;

    static byte[] image(String format) {
        try {
            BufferedImage img = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, format, out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    UUID asset(String filename, String type, AssetPurpose purpose, Visibility visibility, byte[] bytes) {
        return TenantContext.runAs(t.tenantId(), () -> assets.store(bytes, new ImportRequest(filename, type, purpose, visibility, null)).id());
    }

    UUID png() { return asset("logo.png", "image/png", AssetPurpose.BRANDING, Visibility.PUBLIC, image("png")); }

    static String input(String name, String style, String extra) {
        return ("{\"name\":\"%s\",\"style\":\"%s\",\"accentColor\":\"#1e3a5f\",\"logoAssetId\":null,\"signatures\":[],\"showHours\":true,"
                + "\"showDates\":true,\"showGrade\":true,\"showPeriod\":false,\"showNationalId\":false,\"footerText\":null,\"isDefault\":false%s}")
                .formatted(name, style, extra);
    }

    String create(String name, String extra) {
        MvcTestResult r = api.post(admin, BASE, input(name, "MODERN", extra));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    @Test
    void fullCrud() {
        UUID logo = png();
        UUID sign = asset("firma.jpg", "image/jpeg", AssetPurpose.BRANDING, Visibility.PUBLIC, image("jpg"));
        String body = ("{\"name\":\"Institucional\",\"style\":\"BAND\",\"accentColor\":\"#aa00bb\",\"logoAssetId\":\"%s\","
                + "\"signatures\":[{\"assetId\":\"%s\",\"name\":\"Ana Pérez\",\"role\":\"Rectora\"},{\"assetId\":null,\"name\":\"Luis\",\"role\":\"Decano\"}],"
                + "\"showHours\":false,\"showDates\":true,\"showGrade\":false,\"showPeriod\":true,\"showNationalId\":true,"
                + "\"footerText\":\"Pie\",\"isDefault\":false}").formatted(logo, sign);
        MvcTestResult created = api.post(admin, BASE, body);
        assertThat(created).hasStatus(201).bodyJson().extractingPath("$.usedBy").isEqualTo(0);
        String id = TenantApi.json(created, "$.id");
        assertThat(TenantApi.<String>json(created, "$.logoUrl")).isNotBlank();
        assertThat(TenantApi.<String>json(created, "$.signatures[0].url")).isNotBlank();
        assertThat(TenantApi.<Object>json(created, "$.signatures[1].url")).isNull();

        assertThat(api.get(admin, BASE)).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("Institucional");

        String updated = input("Renombrada", "SOBER", "").replace("\"showHours\":true", "\"showHours\":false");
        assertThat(api.put(admin, BASE + "/" + id, updated)).hasStatusOk().bodyJson().isLenientlyEqualTo(
                "{\"name\":\"Renombrada\",\"style\":\"SOBER\",\"showHours\":false,\"logoAssetId\":null,\"signatures\":[]}");
        assertThat(api.put(admin, BASE + "/" + UUID.randomUUID(), updated)).hasStatus(404);

        assertThat(api.post(admin, BASE, input("renombrada", "CLASSIC", ""))).hasStatus(409);
        assertThat(api.delete(admin, BASE + "/" + id)).hasStatus(204);
        assertThat(api.get(admin, BASE)).hasStatusOk().bodyJson().extractingPath("$").asArray().isEmpty();
        assertThat(api.delete(admin, BASE + "/" + id)).hasStatus(404);
    }

    @Test
    void onlyOneDefault() {
        String a = create("A", "");
        assertThat(api.put(admin, BASE + "/" + a, input("A", "MODERN", "").replace("\"isDefault\":false", "\"isDefault\":true"))).hasStatusOk();
        String b = TenantApi.json(api.post(admin, BASE, input("B", "MODERN", "").replace("\"isDefault\":false", "\"isDefault\":true")), "$.id");
        var list = api.get(admin, BASE);
        assertThat(list).bodyJson().extractingPath("$[?(@.isDefault==true)].id").asArray().containsExactly(b);
        assertThat(list).bodyJson().extractingPath("$[?(@.isDefault==true)]").asArray().hasSize(1);
    }

    @Test
    void deleteInUseIs409() {
        String id = create("Usada", "");
        link("Lectura");
        assertThat(configure(admin, withTemplate(id))).hasStatusOk();
        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$[0].usedBy").isEqualTo(1);
        assertThat(api.delete(admin, BASE + "/" + id)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_TEMPLATE_IN_USE");
        assertThat(configure(admin, withTemplate("null"))).hasStatusOk();
        assertThat(api.delete(admin, BASE + "/" + id)).hasStatus(204);
    }

    @Test
    void defaultTemplateInUseByCoursesWithoutChoiceIs409() {
        String id = TenantApi.json(api.post(admin, BASE, input("Def", "MODERN", "").replace("\"isDefault\":false", "\"isDefault\":true")), "$.id");
        assertThat(configure(admin, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$[0].usedBy").isEqualTo(1);
        assertThat(api.delete(admin, BASE + "/" + id)).hasStatus(409);
    }

    @Test
    void svgLogoIs422() {
        UUID svg = asset("logo.svg", "image/svg+xml", AssetPurpose.BRANDING, Visibility.PUBLIC, "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes());
        assertThat(api.post(admin, BASE, input("S", "CLASSIC", "").replace("\"logoAssetId\":null", "\"logoAssetId\":\"" + svg + "\"")))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_TEMPLATE_IMAGE_INVALID");
    }

    @Test
    void privateOrForeignOrWrongPurposeImagesAre422() {
        UUID priv = asset("p.png", "image/png", AssetPurpose.BRANDING, Visibility.PRIVATE, image("png"));
        UUID other = asset("o.png", "image/png", AssetPurpose.SITE_IMAGE, Visibility.PUBLIC, image("png"));
        for (Object id : new Object[] {priv, other, UUID.randomUUID()}) {
            assertThat(api.post(admin, BASE, input("X" + id, "CLASSIC", "").replace("\"logoAssetId\":null", "\"logoAssetId\":\"" + id + "\"")))
                    .as(String.valueOf(id)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_TEMPLATE_IMAGE_INVALID");
        }
        String sig = "\"signatures\":[{\"assetId\":\"%s\",\"name\":\"N\",\"role\":\"R\"}]".formatted(priv);
        assertThat(api.post(admin, BASE, input("Y", "CLASSIC", "").replace("\"signatures\":[]", sig))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_TEMPLATE_IMAGE_INVALID");
    }

    @Test
    void moreThanThreeSignaturesIs422() {
        String sig = "{\"assetId\":null,\"name\":\"N\",\"role\":\"R\"}";
        String four = "\"signatures\":[" + String.join(",", sig, sig, sig, sig) + "]";
        assertThat(api.post(admin, BASE, input("Z", "CLASSIC", "").replace("\"signatures\":[]", four))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
    }

    @Test
    void invalidFieldsAre422() {
        String[] bad = {
                input("", "CLASSIC", ""),
                input("x".repeat(81), "CLASSIC", ""),
                input("Ok", "FANCY", ""),
                input("Ok", "CLASSIC", "").replace("#1e3a5f", "azul"),
                input("Ok", "CLASSIC", "").replace("\"footerText\":null", "\"footerText\":\"" + "p".repeat(121) + "\""),
                input("Ok", "CLASSIC", "").replace("\"signatures\":[]", "\"signatures\":[{\"assetId\":null,\"name\":\"" + "n".repeat(81) + "\",\"role\":\"r\"}]"),
        };
        for (String b : bad) assertThat(api.post(admin, BASE, b)).as(b).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
    }

    @Test
    void teacherCannotManage() {
        assertThat(api.get(teacher, BASE)).hasStatus(403);
        assertThat(api.post(teacher, BASE, input("T", "CLASSIC", ""))).hasStatus(403);
        assertThat(api.post(teacher, BASE + "/preview", previewBody("APPROVAL"))).hasStatus(403);
        String id = create("Mia", "");
        assertThat(api.put(teacher, BASE + "/" + id, input("T", "CLASSIC", ""))).hasStatus(403);
        assertThat(api.delete(teacher, BASE + "/" + id)).hasStatus(403);
        assertThat(api.get(student, BASE)).hasStatus(403);
    }

    @Test
    void teacherCanListToChooseForHisCourse() {
        create("Visible", "");
        assertThat(api.get(teacher, BASE + "?courseId=" + courseId)).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("Visible");
        assertThat(api.get(student, BASE + "?courseId=" + courseId)).hasStatus(403);
        assertThat(api.get(outsider, BASE + "?courseId=" + courseId)).hasStatus(403);
    }

    /**
     * Ruling 15: quien configura el curso ({@code course:update}) sin {@code certificate:issue} (un rol a medida) también lee la lista
     * para elegir plantilla, solo de ese curso; gestionar sigue pidiendo {@code certificate:manage}.
     */
    @Test
    void courseEditorWithoutIssueCanListToConfigureThatCourse() {
        create("Visible", "");
        UUID editorId = UUID.fromString(api.createUser(admin, "configura"));
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CER2\",\"fullName\":\"Otro\"}"), "$.id");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            UUID role = UUID.randomUUID();
            jdbc.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'cert_config', 'Configura')", role, t.tenantId());
            jdbc.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, 'course:update', node_id, 1 FROM course WHERE id = ?::uuid", t.tenantId(), role, courseId);
            jdbc.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, node_id FROM course WHERE id = ?::uuid", t.tenantId(), editorId, role, courseId);
        });
        String editor = api.login("configura", "ClaveUser123");

        assertThat(api.get(editor, BASE + "?courseId=" + courseId)).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("Visible");
        assertThat(api.get(editor, BASE + "?courseId=" + otherCourse)).hasStatus(403);
        assertThat(api.get(editor, BASE)).hasStatus(403);
        assertThat(api.post(editor, BASE, input("T", "CLASSIC", ""))).hasStatus(403);
        assertThat(api.post(editor, BASE + "/preview", previewBody("APPROVAL"))).hasStatus(403);
    }

    String previewBody(String type) { return "{\"template\":" + input("Vista", "CLASSIC", "") + ",\"type\":\"" + type + "\"}"; }

    @Test
    void previewReturnsAPdf() throws Exception {
        MvcTestResult r = api.post(admin, BASE + "/preview", previewBody("APPROVAL"));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getContentType()).startsWith("application/pdf");
        try (PDDocument doc = Loader.loadPDF(r.getResponse().getContentAsByteArray())) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("María Fernanda López Andrade").contains("Seguridad y salud ocupacional").contains("XXXX-XXXX-XXXX");
        }
        assertThat(api.post(admin, BASE + "/preview", previewBody("OTRO"))).hasStatus(422);
    }

    String withTemplate(String id) {
        String t = "null".equals(id) ? "null" : "\"" + id + "\"";
        return settings(true, false, null, 70, false).replace("}", ",\"templateId\":" + t + "}");
    }

    @Test
    void courseUsesTheChosenTemplate() {
        String id = create("Del curso", "");
        assertThat(api.get(admin, certificate())).bodyJson().extractingPath("$.templateId").isNull();
        assertThat(configure(teacher, withTemplate(id))).hasStatusOk().bodyJson().extractingPath("$.templateId").isEqualTo(id);
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().extractingPath("$.templateId").isEqualTo(id);
        assertThat(configure(teacher, withTemplate(UUID.randomUUID().toString()))).hasStatus(422);
        assertThat(configure(teacher, withTemplate("null"))).hasStatusOk().bodyJson().extractingPath("$.templateId").isNull();
    }

    @Test
    void forCourseFallsBackFromCourseToDefaultToImplicit() {
        UUID course = UUID.fromString(courseId);
        ResolvedTemplate implicit = TenantContext.runAs(t.tenantId(), () -> templates.forCourse(course));
        assertThat(implicit.style()).isEqualTo(CertificateStyle.CLASSIC);
        assertThat(implicit.accentColor()).isEqualTo("#0f3d63");
        assertThat(implicit.signatures()).isEmpty();
        assertThat(implicit.showHours()).isTrue();
        assertThat(implicit.showDates()).isTrue();
        assertThat(implicit.showGrade()).isTrue();
        assertThat(implicit.showPeriod()).isFalse();
        assertThat(implicit.showNationalId()).isFalse();

        api.post(admin, BASE, input("Def", "SOBER", "").replace("\"isDefault\":false", "\"isDefault\":true"));
        String own = create("Propia", "");
        assertThat(TenantContext.runAs(t.tenantId(), () -> templates.forCourse(course)).style()).isEqualTo(CertificateStyle.SOBER);
        assertThat(configure(admin, withTemplate(own))).hasStatusOk();
        UUID logo = png();
        api.put(admin, BASE + "/" + own, input("Propia", "BAND", "").replace("\"logoAssetId\":null", "\"logoAssetId\":\"" + logo + "\""));
        ResolvedTemplate chosen = TenantContext.runAs(t.tenantId(), () -> templates.forCourse(course));
        assertThat(chosen.style()).isEqualTo(CertificateStyle.BAND);
        assertThat(chosen.logo()).isNotEmpty();
    }

    @Test
    void unreadableLogoOrSignatureImageIsSkippedNotFatal() {
        UUID logo = png();
        UUID sign = png();
        String body = input("Rota", "BAND", "").replace("\"logoAssetId\":null", "\"logoAssetId\":\"" + logo + "\"")
                .replace("\"signatures\":[]", "\"signatures\":[{\"assetId\":\"" + sign + "\",\"name\":\"N\",\"role\":\"R\"}]");
        String id = TenantApi.json(api.post(admin, BASE, body), "$.id");
        assertThat(configure(admin, withTemplate(id))).hasStatusOk();
        UUID course = UUID.fromString(courseId);
        ResolvedTemplate ok = TenantContext.runAs(t.tenantId(), () -> templates.forCourse(course));
        assertThat(ok.logo()).isNotEmpty();
        assertThat(ok.signatures().get(0).image()).isNotEmpty();

        // fila READY pero objeto ilegible: S3 caído / objeto ausente / IOException
        org.mockito.Mockito.doThrow(new IllegalStateException("S3 no disponible (simulado)")).when(assets).open(logo);
        org.mockito.Mockito.doThrow(new java.io.UncheckedIOException(new java.io.IOException("objeto ausente"))).when(assets).open(sign);
        ResolvedTemplate broken = TenantContext.runAs(t.tenantId(), () -> templates.forCourse(course));
        assertThat(broken.logo()).isNull();
        assertThat(broken.logoAssetId()).isNull();
        assertThat(broken.signatures()).hasSize(1);
        assertThat(broken.signatures().get(0).image()).isNull();
        assertThat(broken.signatures().get(0).name()).isEqualTo("N");
        assertThat(broken.style()).isEqualTo(CertificateStyle.BAND);
    }
}
