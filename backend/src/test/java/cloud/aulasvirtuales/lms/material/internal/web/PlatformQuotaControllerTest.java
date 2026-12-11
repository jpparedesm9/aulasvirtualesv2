package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformQuotaControllerTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired Materials materials;

    String root;
    UUID rootId;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
        t = fixtures.provision("pq");
    }

    @AfterEach
    void clearDefaults() {
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(rootId, k);
        VideoServiceTestSettings.clear(settings, rootId);
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
    }

    MvcTestResult get(String uri) { return mvc.get().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String uri, String json) {
        return mvc.put().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void onlyPlatformAdminsManageQuotas() {
        assertThat(mvc.get().uri("/api/platform/material/quota-defaults").header("Host", HOST)).hasStatus(401);
        assertThat(mvc.put().uri("/api/platform/tenants/" + t.tenantId() + "/quota").header("Host", HOST)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fileBytesLimit\":1}")).hasStatus(401);
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, "/api/platform/tenants/" + t.tenantId() + "/quota")).hasStatus(403);
        assertThat(api.get(tenantAdmin, "/api/platform/material/quota-defaults")).hasStatus(403);
    }

    @Test
    void defaultsCanBeReadAndChanged() {
        assertThat(get("/api/platform/material/quota-defaults")).hasStatusOk().bodyJson().extractingPath("$.maxFileBytes").isEqualTo(209_715_200);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1073741824,\"maxFileBytes\":104857600}"))
                .hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(1_073_741_824);
        assertThat(get("/api/platform/material/quota-defaults")).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(104_857_600);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":0,\"maxFileBytes\":1}")).hasStatus(422);
        assertThat(put("/api/platform/material/quota-defaults", "{\"maxFileBytes\":1}")).hasStatus(422);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1125899906842625,\"maxFileBytes\":1}")).hasStatus(422);
    }

    @Test
    void institutionOverridesApplyEndToEndAndAreAudited() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/quota";
        assertThat(get(uri)).hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isNull();
        var r = put(uri, "{\"fileBytesLimit\":1000,\"maxFileBytes\":null}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.effectiveFileBytesLimit").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.effectiveMaxFileBytes").isEqualTo(209_715_200);
        assertThat(r).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);

        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PQ1\",\"fullName\":\"Cuotas\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/material/uploads",
                "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":2000}")).hasStatus(409);

        assertThat(put(uri, "{\"fileBytesLimit\":null,\"maxFileBytes\":null}")).hasStatusOk()
                .bodyJson().extractingPath("$.effectiveFileBytesLimit").isEqualTo(5_368_709_120L);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.quota.update".equals(e.action()) && e.detail().contains(t.tenantId().toString()));
    }

    @Test
    void unknownInstitutionsAreNotFound() {
        assertThat(get("/api/platform/tenants/" + UUID.randomUUID() + "/quota")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + UUID.randomUUID() + "/quota", "{\"fileBytesLimit\":10}")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota", "{\"fileBytesLimit\":-5}")).hasStatus(422);
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota", "{\"maxFileBytes\":0}")).hasStatus(422);
    }

    @Test
    void videoQuotasAreManagedLikeFileQuotasAndApplyToUploads() {
        var d = get("/api/platform/material/quota-defaults");
        assertThat(d).hasStatusOk().bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(21_474_836_480L);
        assertThat(d).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(put("/api/platform/material/quota-defaults",
                "{\"fileBytesLimit\":1073741824,\"maxFileBytes\":104857600,\"videoBytesLimit\":2147483648,\"maxVideoBytes\":1073741824}"))
                .hasStatusOk().bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(2_147_483_648L);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1,\"maxFileBytes\":1,\"videoBytesLimit\":0}")).hasStatus(422);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1,\"maxFileBytes\":1,\"maxVideoBytes\":1125899906842625}")).hasStatus(422);

        String uri = "/api/platform/tenants/" + t.tenantId() + "/quota";
        var r = put(uri, "{\"fileBytesLimit\":null,\"maxFileBytes\":null,\"videoBytesLimit\":1000,\"maxVideoBytes\":null}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.effectiveVideoBytesLimit").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.effectiveMaxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(r).bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(1000);
        assertThat(put(uri, "{\"videoBytesLimit\":-1}")).hasStatus(422);
        assertThat(put(uri, "{\"maxVideoBytes\":1125899906842625}")).hasStatus(422);

        FakeVideoService.get().reset();
        VideoServiceTestSettings.configure(settings, rootId, FakeVideoService.get().baseUrl());
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PQV\",\"fullName\":\"Vídeo\"}"), "$.id");
        String section = TenantApi.json(api.post(admin, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"S\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"a.mp4\",\"sizeBytes\":2000,\"contentType\":\"video/mp4\"}".formatted(section))).hasStatus(409);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.quota.update".equals(e.action()) && e.detail().contains("video=1000"));
    }

    /** M10: el PUT de la institución REEMPLAZA las cuatro cuotas; las ausentes equivalen a nulo y borran el override. */
    @Test
    void tenantPutReplacesAllFourQuotasSoAbsentFieldsClearTheOverride() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/quota";
        assertThat(put(uri, "{\"fileBytesLimit\":1000,\"maxFileBytes\":500,\"videoBytesLimit\":2000,\"maxVideoBytes\":700}"))
                .hasStatusOk().bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(700);
        // un cliente de la fase 1 que solo envía archivos borra también el override de vídeo
        var r = put(uri, "{\"fileBytesLimit\":1000,\"maxFileBytes\":500}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.videoBytesLimit").isNull();
        assertThat(r).bodyJson().extractingPath("$.maxVideoBytes").isNull();
        assertThat(r).bodyJson().extractingPath("$.effectiveVideoBytesLimit").isEqualTo(21_474_836_480L);
        assertThat(r).bodyJson().extractingPath("$.effectiveMaxVideoBytes").isEqualTo(1_073_741_824);
    }

    /** Key saved and "Conectar" pressed (a webhook secret stored). */
    private void connectNexora() { settings.update(rootId, FakeNexora.get().connectedSettings()); }

    /** The per-institution meeting provider rides on the meetings endpoint: null = the platform's; the PUT is audited. */
    @Test
    void providerOverrideRoundTripsAndAudits() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/meetings";
        connectNexora();
        var assigned = put(uri, "{\"enabled\":true,\"provider\":\"NEXORA\"}");
        assertThat(assigned).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("NEXORA");
        assertThat(assigned).bodyJson().extractingPath("$.effectiveProvider").isEqualTo("NEXORA");
        assertThat(assigned).bodyJson().extractingPath("$.enabled").isEqualTo(true);
        assertThat(get(uri)).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("NEXORA");
        assertThat(TenantContext.runAs(t.tenantId(), materials::meetingsProvider)).isEqualTo("NEXORA");
        assertThat(settings.recentAudit(20)).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("calendar.meetings.update");
            assertThat(a.detail()).isEqualTo("tenant=" + t.tenantId() + " enabled=true provider=NEXORA");
        });

        // an override can pin REALTIMEKIT while the platform default is NEXORA
        settings.update(rootId, Map.of(SettingKeys.MEETINGS_PROVIDER, "NEXORA"));
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"REALTIMEKIT\"}")).hasStatusOk().bodyJson().extractingPath("$.effectiveProvider").isEqualTo("REALTIMEKIT");

        // null (or absent) = the platform's
        var cleared = put(uri, "{\"enabled\":true,\"provider\":null}");
        assertThat(cleared).hasStatusOk().bodyJson().extractingPath("$.provider").isNull();
        assertThat(cleared).bodyJson().extractingPath("$.effectiveProvider").isEqualTo("NEXORA");
        settings.clear(rootId, SettingKeys.MEETINGS_PROVIDER);
        assertThat(put(uri, "{\"enabled\":true}")).hasStatusOk().bodyJson().extractingPath("$.effectiveProvider").isEqualTo("REALTIMEKIT");
        assertThat(TenantContext.runAs(t.tenantId(), materials::meetingsProvider)).isEqualTo("REALTIMEKIT");
        assertThat(settings.recentAudit(20)).anySatisfy(a -> assertThat(a.detail()).isEqualTo("tenant=" + t.tenantId() + " enabled=true provider=default"));
    }

    @Test
    void nexoraWithTheKeyButNotConnectedCannotBeAssigned() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/meetings";
        settings.update(rootId, FakeNexora.get().keyOnlySettings());
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"NEXORA\"}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        // nor through the platform default
        settings.update(rootId, Map.of(SettingKeys.MEETINGS_PROVIDER, "NEXORA"));
        assertThat(put(uri, "{\"enabled\":true}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        settings.clear(rootId, SettingKeys.MEETINGS_PROVIDER);
        assertThat(get(uri)).hasStatusOk().bodyJson().extractingPath("$.provider").isNull();
    }

    @Test
    void anInstitutionOnNexoraCanBeTurnedOffOrLeftAsIsAfterNexoraIsDisconnected() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/meetings";
        connectNexora();
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"NEXORA\"}")).hasStatusOk();
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        // unchanged: no check
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"NEXORA\"}")).hasStatusOk();
        // turning it off never fails
        var off = put(uri, "{\"enabled\":false,\"provider\":\"NEXORA\"}");
        assertThat(off).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);
        // but turning it back on with Nexora disconnected does
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"NEXORA\"}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        // and moving it to RealtimeKit is always possible
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"REALTIMEKIT\"}")).hasStatusOk();
    }

    @Test
    void invalidProviderRejected() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/meetings";
        for (String bad : new String[] { "ZOOM", "nexora", "PLATFORM", "" }) {
            assertThat(put(uri, "{\"enabled\":true,\"provider\":\"" + bad + "\"}")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        }
        // NEXORA needs Nexora connected (spec 4.7); REALTIMEKIT does not
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"NEXORA\"}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(get(uri)).hasStatusOk().bodyJson().extractingPath("$.provider").isNull();
        assertThat(put(uri, "{\"enabled\":true,\"provider\":\"REALTIMEKIT\"}")).hasStatusOk();
    }
}
