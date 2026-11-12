package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.theming.ThemeAssets;
import cloud.aulasvirtuales.lms.theming.internal.repo.ThemeRepository;
import cloud.aulasvirtuales.lms.theming.internal.repo.TenantThemeRepository;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class ThemeFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Assets assets;
    @Autowired TenantThemeRepository tenantThemes;
    @Autowired ThemeRepository themes;
    @Autowired ThemeContrastValidator contrast;
    @Autowired PlatformTransactionManager txManager;
    @Autowired ThemeAssets themeAssets;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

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

    private MvcTestResult publicTheme(String host) {
        return mvc.get().uri("/api/public/theme").header("Host", host).exchange();
    }

    private MvcTestResult platformToggle(String code, boolean enabled) {
        return mvc.patch().uri("/api/platform/themes/" + code).header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":" + enabled + "}").exchange();
    }

    /** Sube y completa un asset del tenant indicado enviando todas las cabeceras firmadas del ticket. */
    private UUID uploadAsset(TestFixtures.ProvisionedTenant owner, UploadRequest.Visibility visibility) throws Exception {
        byte[] png = "png".getBytes();
        UploadTicket ticket = TenantContext.runAs(owner.tenantId(), () ->
                assets.requestUpload(new UploadRequest("logo.png", "image/png", png.length, visibility), owner.adminUserId()));
        HttpRequest.Builder put = HttpRequest.newBuilder(URI.create(ticket.uploadUrl()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(png));
        ticket.headers().forEach(put::header);   // todas las cabeceras firmadas (Content-Type, If-None-Match...)
        HttpClient.newHttpClient().send(put.build(), HttpResponse.BodyHandlers.discarding());
        TenantContext.runAs(owner.tenantId(), () -> assets.complete(ticket.assetId()));
        return ticket.assetId();
    }

    @Test
    void newTenantGetsDefaultThemeAndPublicEndpointIsCacheable() {
        MvcTestResult r = mvc.get().uri("/api/public/theme").header("Host", t.host()).exchange();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("aulas");
        assertThat(r).bodyJson().extractingPath("$.tokens.color.accent.default").isEqualTo("#5d54e8");
        String etag = r.getResponse().getHeader("ETag");
        assertThat(etag).isNotBlank();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("max-age=60");
        assertThat(mvc.get().uri("/api/public/theme").header("Host", t.host()).header("If-None-Match", etag)).hasStatus(304);
    }

    @Test
    void tenantPicksThemeAndOverridesTokens() {
        assertThat(mvc.get().uri("/api/tenant/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$[*].code").asArray().contains("aulas", "aurora", "campus", "slate", "sunset");

        assertThat(putTheme("{\"themeCode\":\"slate\",\"overrides\":{\"color\":{\"accent\":{\"default\":\"#ff0066\"}},\"radius\":{\"md\":4}},\"customCss\":\".brand{letter-spacing:.02em}\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("slate");

        MvcTestResult pub = mvc.get().uri("/api/public/theme").header("Host", t.host()).exchange();
        assertThat(pub).bodyJson().extractingPath("$.tokens.color.accent.default").isEqualTo("#ff0066");
        assertThat(pub).bodyJson().extractingPath("$.tokens.color.accent.hover").isEqualTo("#7dd3fc");   // heredado de slate
        assertThat(pub).bodyJson().extractingPath("$.tokens.color.fg.default").isEqualTo("#e2e8f0");   // heredado de slate
        assertThat(pub).bodyJson().extractingPath("$.tokens.radius.md").isEqualTo(4);
        assertThat(pub).bodyJson().extractingPath("$.customCss").isEqualTo(".brand{letter-spacing:.02em}");
    }

    @Test
    void invalidOverridesUnknownThemeAndHugeCssAreRejected() {
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{\"color\":{\"accent\":{\"default\":\"rojo\"}}}}"))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("THEME_INVALID");
        assertThat(putTheme("{\"themeCode\":\"noexiste\",\"overrides\":{}}")).hasStatus(422);
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"" + "a".repeat(20001) + "\"}")).hasStatus(422);
    }



    @Test
    void fontFamilyInjectionIsRejected() {
        for (String bad : List.of("a;b", "x{y", "</style><script>", "x} @import url(//evil)")) {
            assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{\"font\":{\"sans\":\""
                    + bad.replace("\"", "\\\"") + "\"}}}")).as(bad).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("THEME_INVALID");
        }
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{\"font\":{\"sans\":\"Source Sans 3\"}}}")).hasStatusOk();
    }

    @Test
    void customCssIsHardenedAndBoundedAt20000() {
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"a{}</style><script>x</script>\"}")).hasStatus(422);
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"@import 'https://evil/x.css';\"}")).hasStatus(422);
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\".brand{color:#fff}\"}")).hasStatusOk();
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"" + "a".repeat(20000) + "\"}")).hasStatusOk();
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"" + "a".repeat(20001) + "\"}")).hasStatus(422);
    }

    @Test
    void etagChangesWithContentAndHonorsStaleAndWeakValidators() {
        MvcTestResult first = publicTheme(t.host());
        String etag1 = first.getResponse().getHeader("ETag");
        assertThat(first.getResponse().getHeaders("ETag")).hasSize(1);
        assertThat(publicTheme(t.host()).getResponse().getHeader("ETag")).isEqualTo(etag1);   // estable para el mismo contenido

        assertThat(putTheme("{\"themeCode\":\"campus\",\"overrides\":{}}")).hasStatusOk();

        MvcTestResult stale = mvc.get().uri("/api/public/theme").header("Host", t.host()).header("If-None-Match", etag1).exchange();
        assertThat(stale).hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("campus");
        String etag2 = stale.getResponse().getHeader("ETag");
        assertThat(etag2).isNotBlank().isNotEqualTo(etag1);

        MvcTestResult weak = mvc.get().uri("/api/public/theme").header("Host", t.host()).header("If-None-Match", "W/" + etag2).exchange();
        assertThat(weak).hasStatus(304);
        assertThat(weak.getResponse().getHeader("Cache-Control")).contains("max-age=60");
        assertThat(mvc.get().uri("/api/public/theme").header("Host", t.host())
                .header("If-None-Match", "\"otro\", " + etag2)).hasStatus(304);
    }

    @Test
    void concurrentFirstWritesYieldSingleRowAndBothSucceed() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> tenantThemes.deleteAll()));

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> calls = List.of("campus", "slate").stream().<Callable<Integer>>map(code -> () -> {
                go.await();
                return putTheme("{\"themeCode\":\"" + code + "\",\"overrides\":{}}").getResponse().getStatus();
            }).toList();
            List<Future<Integer>> futures = calls.stream().map(pool::submit).toList();
            go.countDown();
            for (Future<Integer> f : futures) assertThat(f.get()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        long rows = TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> tenantThemes.count()));
        assertThat(rows).isEqualTo(1);
    }

    @Test
    void otherTenantsAreIsolatedFromMyTheme() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("thm");
        assertThat(putTheme("{\"themeCode\":\"slate\",\"overrides\":{\"color\":{\"accent\":{\"default\":\"#ff0066\"}}}}")).hasStatusOk();
        assertThat(publicTheme(other.host())).bodyJson().extractingPath("$.themeCode").isEqualTo("aulas");
        assertThat(publicTheme(other.host())).bodyJson().extractingPath("$.tokens.color.accent.default").isEqualTo("#5d54e8");
    }

    @Test
    void nonAdminCannotManageThemeAndTenantAdminCannotUsePlatformApi() throws Exception {
        var created = mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"docente\",\"email\":\"docente@%s.test\",\"displayName\":\"D\",\"password\":\"ClaveUser123\"}"
                        .formatted(t.slug())).exchange();
        assertThat(created).hasStatus(201);
        String docente = login(t.host(), "docente", "ClaveUser123");

        assertThat(mvc.put().uri("/api/tenant/theme").header("Host", t.host()).header("Authorization", "Bearer " + docente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"themeCode\":\"slate\",\"overrides\":{}}")).hasStatus(403);
        assertThat(mvc.get().uri("/api/tenant/theme").header("Host", t.host()).header("Authorization", "Bearer " + docente)).hasStatus(403);

        assertThat(mvc.get().uri("/api/platform/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin)).hasStatus(403);
        assertThat(mvc.patch().uri("/api/platform/themes/sunset").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).hasStatus(403);
    }

    @Test
    void disabledThemeKeepsServingForTenantsAlreadyUsingItAndCanBeKept() {
        assertThat(putTheme("{\"themeCode\":\"sunset\",\"overrides\":{}}")).hasStatusOk();
        try {
            assertThat(platformToggle("sunset", false)).hasStatusOk();
            assertThat(publicTheme(t.host())).bodyJson().extractingPath("$.themeCode").isEqualTo("sunset");
            // conservar el tema deshabilitado al editar overrides es válido; elegirlo desde otro tema, no
            assertThat(putTheme("{\"themeCode\":\"sunset\",\"overrides\":{\"radius\":{\"md\":2}}}")).hasStatusOk();
            assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{}}")).hasStatusOk();
            assertThat(putTheme("{\"themeCode\":\"sunset\",\"overrides\":{}}")).hasStatus(422);
        } finally {
            platformToggle("sunset", true);
        }
    }

    @Test
    void defaultThemeCannotBeDisabledAndToggleRequiresFlag() {
        assertThat(platformToggle("aulas", false)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("THEME_INVALID");
        assertThat(mvc.patch().uri("/api/platform/themes/sunset").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).hasStatus(422);
        assertThat(platformToggle("noexiste", true)).hasStatus(404);
    }

    @Test
    void platformCanDisableThemeAndTenantsCannotPickIt() {
        try {
            assertThat(platformToggle("sunset", false)).hasStatusOk();
            assertThat(putTheme("{\"themeCode\":\"sunset\",\"overrides\":{}}")).hasStatus(422);
            assertThat(mvc.get().uri("/api/tenant/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                    .bodyJson().extractingPath("$[*].code").asArray().doesNotContain("sunset");
        } finally {
            platformToggle("sunset", true);
        }
    }

    @Test
    void themeAssetsGivesTheLogoOfTheCurrentInstitution() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("thm");
        assertThat(TenantContext.runAs(t.tenantId(), () -> themeAssets.logoAssetId())).isEmpty();
        UUID logo = UUID.randomUUID();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> {
            tenantThemes.deleteAll();
            tenantThemes.flush();
            jdbc.update("""
                    INSERT INTO asset (id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                    VALUES (?, ?, ?, 'image/png', 3, 'logo.png', 'PUBLIC', 'READY', 'BRANDING')""",
                    logo, t.tenantId(), "t/" + t.tenantId() + "/pub/2026/" + logo);
            var row = new cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme("aulas");
            row.update("aulas", java.util.Map.of(), logo, null, "");
            tenantThemes.save(row);
        }));

        assertThat(TenantContext.runAs(t.tenantId(), () -> themeAssets.logoAssetId())).contains(logo);
        assertThat(TenantContext.runAs(other.tenantId(), () -> themeAssets.logoAssetId())).isEmpty();
    }

    /** Deja la fila de la institución con unos overrides dados sin pasar por {@code ThemeService} (simula datos anteriores a la regla). */
    private void saveRowDirectly(String themeCode, java.util.Map<String, Object> overrides) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> {
            tenantThemes.deleteAll();
            tenantThemes.flush();
            var row = new cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme(themeCode);
            row.update(themeCode, overrides, null, null, "");
            tenantThemes.save(row);
        }));
    }

    private static final java.util.Map<String, Object> MUTED_FAILING =
            java.util.Map.of("color", java.util.Map.of("fg", java.util.Map.of("muted", "#bbbbbb")));

    @Test
    void everyCatalogThemePassesContrast() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        var all = TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> themes.findAll()));
        assertThat(all).isNotEmpty();
        for (var theme : all) {
            assertThat(contrast.check(theme.getTokens())).as(theme.getCode()).isEmpty();
        }
    }

    @Test
    void rejectsOverrideThatMakesTextUnreadable() {
        assertThat(putTheme("{\"themeCode\":\"aulas\",\"overrides\":{\"color\":{\"fg\":{\"muted\":\"#bbbbbb\"}}}}"))
                .hasStatus(422).bodyJson().satisfies(j -> {
                    assertThat(j).extractingPath("$.code").isEqualTo("THEME_INVALID");
                    assertThat(j).extractingPath("$.errors[0].field").isEqualTo("color.fg.muted");
                    assertThat(j).extractingPath("$.errors[0].message").asString().doesNotContain(":").startsWith("contraste ");
                });
    }

    @Test
    void unrelatedChangeIsAllowedWhenSavedThemeAlreadyFails() {
        // el almacenamiento no está configurado en la prueba: el cambio ajeno al color es el CSS propio
        saveRowDirectly("aulas", MUTED_FAILING);
        assertThat(putTheme("{\"themeCode\":\"aulas\",\"overrides\":{\"color\":{\"fg\":{\"muted\":\"#bbbbbb\"}}},\"customCss\":\".brand{letter-spacing:.02em}\"}"))
                .hasStatusOk();
    }

    @Test
    void worseningAFailingPairIsRejected() {
        saveRowDirectly("aulas", MUTED_FAILING);
        assertThat(putTheme("{\"themeCode\":\"aulas\",\"overrides\":{\"color\":{\"fg\":{\"muted\":\"#dddddd\"}}}}"))
                .hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("color.fg.muted");
    }

    @Test
    void switchingToACleanCatalogThemeIsAllowed() {
        saveRowDirectly("aulas", MUTED_FAILING);
        assertThat(putTheme("{\"themeCode\":\"campus\",\"overrides\":{}}")).hasStatusOk();
    }

    /** Blanco roto: 5,16 a 1 sobre el acento de aulas (#5d54e8), 2,05 a 1 sobre el de slate (#38bdf8). */
    @Test
    void keepingOverridesThatFailOnlyOnTheNewBaseIsRejected() {
        String overrides = "{\"color\":{\"fg\":{\"onBrand\":\"#fafafa\"}}}";
        assertThat(putTheme("{\"themeCode\":\"aulas\",\"overrides\":" + overrides + "}")).hasStatusOk();
        assertThat(putTheme("{\"themeCode\":\"slate\",\"overrides\":" + overrides + "}"))
                .hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("color.fg.onBrand");
    }

    @Test
    void legacyNonHexOverrideDoesNotBreakSaving() {
        saveRowDirectly("aulas", java.util.Map.of("color", java.util.Map.of("fg", java.util.Map.of("muted", "rojo"))));
        assertThat(putTheme("{\"themeCode\":\"aulas\",\"overrides\":{},\"customCss\":\".brand{letter-spacing:.02em}\"}")).hasStatusOk();
    }
}
