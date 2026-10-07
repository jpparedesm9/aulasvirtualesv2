package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class ThemeFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Assets assets;

    TestFixtures.ProvisionedTenant t;
    String admin;
    String root;

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("thm");
        admin = login(t.host(), t.adminEmail(), t.adminPassword());
        root = login("aulasvirtuales.cloud", "root@aulasvirtuales.cloud", "RootPassw0rd!");
    }

    private String login(String host, String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult putTheme(String json) {
        return mvc.put().uri("/api/tenant/theme").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void newTenantGetsDefaultThemeAndPublicEndpointIsCacheable() {
        MvcTestResult r = mvc.get().uri("/api/public/theme").header("Host", t.host()).exchange();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("aurora");
        assertThat(r).bodyJson().extractingPath("$.tokens.colors.primary").isEqualTo("#2563eb");
        String etag = r.getResponse().getHeader("ETag");
        assertThat(etag).isNotBlank();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("max-age=60");
        assertThat(mvc.get().uri("/api/public/theme").header("Host", t.host()).header("If-None-Match", etag)).hasStatus(304);
    }

    @Test
    void tenantPicksThemeAndOverridesTokens() {
        assertThat(mvc.get().uri("/api/tenant/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$[*].code").asArray().contains("aurora", "campus", "slate", "sunset");

        assertThat(putTheme("{\"themeCode\":\"slate\",\"overrides\":{\"colors\":{\"primary\":\"#ff0066\"},\"shape\":{\"radiusPx\":4}},\"customCss\":\".brand{letter-spacing:.02em}\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("slate");

        MvcTestResult pub = mvc.get().uri("/api/public/theme").header("Host", t.host()).exchange();
        assertThat(pub).bodyJson().extractingPath("$.tokens.colors.primary").isEqualTo("#ff0066");
        assertThat(pub).bodyJson().extractingPath("$.tokens.colors.text").isEqualTo("#e2e8f0");   // heredado de slate
        assertThat(pub).bodyJson().extractingPath("$.tokens.shape.radiusPx").isEqualTo(4);
        assertThat(pub).bodyJson().extractingPath("$.customCss").isEqualTo(".brand{letter-spacing:.02em}");
    }

    @Test
    void invalidOverridesUnknownThemeAndHugeCssAreRejected() {
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{\"colors\":{\"primary\":\"rojo\"}}}"))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("THEME_INVALID");
        assertThat(putTheme("{\"themeCode\":\"noexiste\",\"overrides\":{}}")).hasStatus(422);
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"" + "a".repeat(20001) + "\"}")).hasStatus(422);
    }

    @Test
    void logoAssetAppearsAsPublicUrl() throws Exception {
        byte[] png = "png".getBytes();
        UploadTicket ticket = TenantContext.runAs(t.tenantId(), () ->
                assets.requestUpload(new UploadRequest("logo.png", "image/png", png.length, UploadRequest.Visibility.PUBLIC), t.adminUserId()));
        HttpRequest.Builder put = HttpRequest.newBuilder(URI.create(ticket.uploadUrl()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(png));
        ticket.headers().forEach(put::header);   // todas las cabeceras firmadas (Content-Type, If-None-Match...)
        HttpClient.newHttpClient().send(put.build(), HttpResponse.BodyHandlers.discarding());
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));

        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"logoAssetId\":\"" + ticket.assetId() + "\"}")).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/theme").header("Host", t.host())).bodyJson()
                .extractingPath("$.logoUrl").asString().contains("/t/" + t.tenantId() + "/");

        // un asset inexistente (o de otro tenant: invisible por RLS) no puede usarse como logo
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"logoAssetId\":\"" + UUID.randomUUID() + "\"}")).hasStatus(422);
    }

    @Test
    void platformCanDisableThemeAndTenantsCannotPickIt() {
        assertThat(mvc.patch().uri("/api/platform/themes/sunset").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).hasStatusOk();
        assertThat(putTheme("{\"themeCode\":\"sunset\",\"overrides\":{}}")).hasStatus(422);
        assertThat(mvc.get().uri("/api/tenant/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .bodyJson().extractingPath("$[*].code").asArray().doesNotContain("sunset");
        mvc.patch().uri("/api/platform/themes/sunset").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}").exchange();
    }
}
