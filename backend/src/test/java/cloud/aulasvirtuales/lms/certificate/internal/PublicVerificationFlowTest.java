package cloud.aulasvirtuales.lms.certificate.internal;

import static org.mockito.Mockito.doReturn;
import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest.Visibility;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Verificación pública (spec frente C §7, §10): sin sesión, por código y en el dominio de la institución; válido, revocado (sin PDF
 * ni motivo), inexistente y de otra institución con el mismo 404; cédula enmascarada solo si la plantilla la imprimía; la institución
 * suspendida sigue verificando y nada más; límite por IP. Cada petición llega como desde el BFF con una IP propia (salvo en la prueba
 * del límite), así el cupo de 30 por minuto solo lo agota esa prueba.
 */
@Import(TemplateFlowTest.MemoryStorage.class)
class PublicVerificationFlowTest extends CertificateFlowSupport {

    static final String VERIFY = "/api/public/certificates/";
    static final AtomicInteger IPS = new AtomicInteger();

    @Autowired Environment env;
    @Autowired TenantLookup tenants;
    @Autowired Assets assets;
    @Autowired InMemoryObjectStorage storage;

    static String nextIp() {
        int n = IPS.incrementAndGet();
        return "10.88." + (n / 250) + "." + (n % 250 + 1);
    }

    MvcTestResult fetch(String host, String path, String ip) {
        return mvc.get().uri(URI.create(path)).header("Host", host)
                .header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token"))
                .header("X-Forwarded-For", ip).exchange();
    }

    MvcTestResult verify(String code) { return fetch(t.host(), VERIFY + code, nextIp()); }

    MvcTestResult pdf(String code) { return fetch(t.host(), VERIFY + code + "/pdf", nextIp()); }

    /** Emite a mano y devuelve {id, código}. */
    String[] issue(String userId, String type) {
        MvcTestResult r = api.post(teacher, certificate() + "/issue", "{\"userId\":\"%s\",\"type\":\"%s\",\"note\":null}".formatted(userId, type));
        assertThat(r).hasStatus(201);
        return new String[] {TenantApi.json(r, "$.id"), TenantApi.json(r, "$.code")};
    }

    void revoke(String id, String reason) {
        assertThat(api.post(admin, "/api/tenant/certificates/" + id + "/revoke", "{\"reason\":\"%s\"}".formatted(reason))).hasStatus(204);
    }

    void status(UUID tenantId, String status) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            new JdbcTemplate(ds).update("UPDATE tenant SET status = ? WHERE id = ?", status, tenantId);
        } finally {
            ds.destroy();
        }
        tenants.evict(tenantId);
    }

    static String body(MvcTestResult r) { return TenantApi.body(r); }

    @Test
    void validCertificateShowsWhatWasPrintedAndItsPdf() {
        assertThat(api.patch(admin, base(), "{\"hours\":40,\"startAt\":\"2026-11-10T13:00:00Z\",\"endAt\":\"2026-11-21T04:30:00Z\"}"))
                .hasStatusOk();
        UUID logo = TenantContext.runAs(t.tenantId(), () -> assets.store(TemplateFlowTest.image("png"),
                new ImportRequest("logo.png", "image/png", AssetPurpose.BRANDING, Visibility.PUBLIC, null)).id());
        assertThat(api.put(admin, "/api/tenant/theme", "{\"themeCode\":\"slate\",\"overrides\":{},\"logoAssetId\":\"%s\"}".formatted(logo)))
                .hasStatusOk();
        String logoUrl = TenantApi.json(fetch(t.host(), "/api/public/theme", nextIp()), "$.logoUrl");
        assertThat(logoUrl).isNotBlank();
        String code = issue(studentId, "PARTICIPATION")[1];

        MvcTestResult r = verify(code);
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(r).bodyJson().isStrictlyEqualTo("""
                {"status":"VALID","type":"PARTICIPATION","participantName":"Usuario alumna","nationalIdMasked":null,
                 "courseName":"Certificado 1","hours":40.0,"start":"2026-11-10","end":"2026-11-20","issuedAt":"%s","issuedOn":"%s","revokedAt":null,"revokedOn":null,
                 "code":"%s","institution":{"name":"Instituto %s","logoUrl":"%s"}}"""
                .formatted(TenantApi.<String>json(r, "$.issuedAt"), TenantApi.<String>json(r, "$.issuedOn"), code, t.slug(), logoUrl));

        MvcTestResult file = pdf(code);
        assertThat(file).hasStatusOk().hasContentType("application/pdf");
        assertThat(file.getResponse().getHeader("Content-Disposition")).startsWith("inline");
        assertThat(file.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(new String(file.getResponse().getContentAsByteArray(), 0, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    @Test
    void datesAreTheDayPrintedInThePlatformZone() {
        doReturn(Instant.parse("2026-12-01T03:00:00Z")).when(clock).now();   // 22:00 del 30 de noviembre en Guayaquil
        String[] issued = issue(studentId, "PARTICIPATION");
        revoke(issued[0], "Error de carga");   // la revocación toma la hora real
        MvcTestResult r = verify(issued[1]);
        assertThat(r).bodyJson().extractingPath("$.issuedOn").isEqualTo("2026-11-30");
        assertThat(r).bodyJson().extractingPath("$.revokedOn")
                .isEqualTo(java.time.LocalDate.ofInstant(Instant.parse(TenantApi.<String>json(r, "$.revokedAt")), java.time.ZoneId.of("America/Guayaquil")).toString());
    }

    @Test
    void revokedShowsRevokedWithoutPdfNorReason() {
        String[] issued = issue(studentId, "PARTICIPATION");
        revoke(issued[0], "Motivo reservado de la secretaria");

        MvcTestResult r = verify(issued[1]);
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("REVOKED");
        assertThat(r).bodyJson().extractingPath("$.revokedAt").isNotNull();
        assertThat(r).bodyJson().extractingPath("$.participantName").isEqualTo("Usuario alumna");
        assertThat(body(r)).doesNotContain("Motivo reservado").doesNotContainIgnoringCase("reason");

        MvcTestResult file = pdf(issued[1]);
        assertThat(file).hasStatus(404);
        assertThat(file.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(file)).isEqualTo(body(verify("ZZZZ-ZZZZ-ZZZZ")));
    }

    /** El PDF ya no está en el almacén (respaldo restaurado sin archivos): el mismo 404 que un código desconocido, no un 500. */
    @Test
    void missingPdfObjectIsTheSame404() {
        String code = issue(studentId, "PARTICIPATION")[1];
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            storage.delete(new JdbcTemplate(ds).queryForObject(
                    "SELECT a.storage_key FROM certificate c JOIN asset a ON a.id = c.pdf_asset_id WHERE c.code = ?", String.class, code));
        } finally {
            ds.destroy();
        }

        MvcTestResult file = pdf(code);
        assertThat(file).hasStatus(404);
        assertThat(file.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(file)).isEqualTo(body(verify("ZZZZ-ZZZZ-ZZZZ")));
        assertThat(verify(code)).hasStatusOk();   // la verificación sigue diciendo «válido»
    }

    @Test
    void unknownAndOtherInstitutionAreTheSame404() {
        String code = issue(studentId, "PARTICIPATION")[1];
        TestFixtures.ProvisionedTenant other = fixtures.provision("certother");

        MvcTestResult unknown = fetch(other.host(), VERIFY + "ZZZZ-ZZZZ-ZZZZ", nextIp());
        MvcTestResult foreign = fetch(other.host(), VERIFY + code, nextIp());
        assertThat(unknown).hasStatus(404);
        assertThat(foreign).hasStatus(404);
        assertThat(foreign.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(foreign)).isEqualTo(body(unknown)).doesNotContain(code).doesNotContain(code.replace("-", ""));
        assertThat(fetch(other.host(), VERIFY + code + "/pdf", nextIp())).hasStatus(404);

        // en su institución sí, y cualquier otra forma (corta, rara, otra ruta u otro método) es el mismo 404
        assertThat(verify(code)).hasStatusOk();
        for (String bad : List.of("abc", "K7P3-9QX2-M4T", "K7P3-9QX2-M4TDX", "UUUU-UUUU-UUUU", code + "/otra", code + "/pdf/x")) {
            MvcTestResult r = fetch(t.host(), VERIFY + bad, nextIp());
            assertThat(r).as(bad).hasStatus(404);
            assertThat(body(r)).as(bad).isEqualTo(body(unknown));
        }
        MvcTestResult post = mvc.post().uri(VERIFY + code).header("Host", t.host())
                .header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token")).header("X-Forwarded-For", nextIp())
                .exchange();
        assertThat(post).hasStatus(404);
        assertThat(body(post)).isEqualTo(body(unknown));
    }

    @Test
    void nationalIdIsMaskedAndOnlyIfTheTemplatePrintedIt() {
        assertThat(api.patch(admin, "/api/tenant/users/" + studentId, "{\"nationalId\":\"1712345678\"}")).hasStatusOk();
        String hidden = issue(studentId, "PARTICIPATION")[1];   // plantilla implícita: cédula apagada
        assertThat(verify(hidden)).hasStatusOk().bodyJson().extractingPath("$.nationalIdMasked").isNull();

        assertThat(api.post(admin, TemplateFlowTest.BASE, TemplateFlowTest.input("Con cédula", "CLASSIC", "")
                .replace("\"isDefault\":false", "\"isDefault\":true").replace("\"showNationalId\":false", "\"showNationalId\":true")))
                .hasStatus(201);
        String shown = issue(studentId, "APPROVAL")[1];
        MvcTestResult r = verify(shown);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.nationalIdMasked").isEqualTo("•••••• 5678");
        assertThat(body(r)).doesNotContain("1712345678").doesNotContain("123456");
    }

    @Test
    void typedCodeIsNormalized() {
        String code = issue(studentId, "PARTICIPATION")[1];
        String spaced = code.toLowerCase().replace("-", "%20");
        for (String typed : List.of(spaced, code.replace("-", ""), code.toLowerCase(), "%20" + code + "%20",
                code.replace('0', 'o').replace('1', 'l'))) {
            MvcTestResult r = verify(typed);
            assertThat(r).as(typed).hasStatusOk().bodyJson().extractingPath("$.code").isEqualTo(code);
        }
        assertThat(pdf(spaced)).hasStatusOk();
    }

    @Test
    void suspendedInstitutionStillVerifiesAndNothingElse() {
        String[] issued = issue(studentId, "PARTICIPATION");
        String revoked = issue(studentId, "APPROVAL")[0];
        revoke(revoked, "Error");
        status(t.tenantId(), "SUSPENDED");

        MvcTestResult r = verify(issued[1]);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("VALID");
        assertThat(r).bodyJson().extractingPath("$.institution.name").isEqualTo("Instituto " + t.slug());
        assertThat(pdf(issued[1])).hasStatusOk().hasContentType("application/pdf");
        assertThat(verify("ZZZZ-ZZZZ-ZZZZ")).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");

        // el resto de la institución sigue cerrado: otras rutas públicas, la API con sesión y la misma ruta con trucos o con otro método
        for (String path : List.of("/api/public/theme", "/api/public/site/home", "/api/tenant/me/certificates", "/api/public/certificates",
                "/api/public/certificatesX/" + issued[1], VERIFY + issued[1] + "/../../theme", VERIFY + "../theme",
                VERIFY + issued[1] + ";x=1", VERIFY + "/" + issued[1], VERIFY + "%2e%2e/theme", "/api/public/./certificates/" + issued[1],
                VERIFY + issued[1] + "%5C..%5Ctheme")) {
            MvcTestResult closed = fetch(t.host(), path, nextIp());
            assertThat(closed).as(path).hasStatus(404);
            assertThat(closed).as(path).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
        }
        MvcTestResult withSession = mvc.get().uri("/api/tenant/me/certificates").header("Host", t.host())
                .header("Authorization", "Bearer " + student).exchange();
        assertThat(withSession).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
        MvcTestResult post = mvc.post().uri(VERIFY + issued[1]).header("Host", t.host())
                .header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token")).header("X-Forwarded-For", nextIp())
                .exchange();
        assertThat(post).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");

        // al reactivarla, todo vuelve
        status(t.tenantId(), "ACTIVE");
        assertThat(fetch(t.host(), "/api/public/theme", nextIp())).hasStatusOk();
    }

    @Test
    void pendingInstitutionIs404() {
        String code = issue(studentId, "PARTICIPATION")[1];
        status(t.tenantId(), "PENDING");
        assertThat(verify(code)).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
        assertThat(pdf(code)).hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
        status(t.tenantId(), "ACTIVE");
        assertThat(verify(code)).hasStatusOk();
    }

    @Test
    void rateLimitedPerIp() {
        String code = issue(studentId, "PARTICIPATION")[1];
        String ip = nextIp();
        for (int i = 0; i < 30; i++) {
            String path = VERIFY + (i % 3 == 0 ? "ZZZZ-ZZZZ-ZZZZ" : i % 3 == 1 ? code : code + "/pdf");   // un solo contador para todo
            assertThat(fetch(t.host(), path, ip).getResponse().getStatus()).as("petición %d", i + 1).isIn(200, 404);
        }
        MvcTestResult limited = fetch(t.host(), VERIFY + code, ip);
        assertThat(limited).hasStatus(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isEqualTo("60");
        assertThat(mvc.head().uri(URI.create(VERIFY + code)).header("Host", t.host())
                .header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token")).header("X-Forwarded-For", ip)
                .exchange()).hasStatus(429);
        assertThat(verify(code)).hasStatusOk();   // otra IP
    }
}
