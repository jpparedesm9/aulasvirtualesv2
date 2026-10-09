package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceService;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteMaintenanceRepository;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/** Modo mantenimiento: ajustes de la institución, retención de plataforma y estado público (spec §6). */
class MaintenanceFlowTest extends AbstractIntegrationTest {

    static final String PLATFORM_HOST = "aulasvirtuales.cloud";
    static final String URI = "/api/tenant/site/maintenance";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired MaintenanceService service;
    @Autowired SiteMaintenanceRepository repo;
    @Autowired TransactionTemplate tx;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String root;

    @BeforeEach
    void setUp() throws Exception {
        t = fixtures.provision("mnt");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
    }

    static String body(boolean enabled, String title, String message, String startsAt, String endsAt, boolean showEndsAt) {
        return "{\"enabled\":" + enabled + ",\"title\":" + title + ",\"message\":" + message + ",\"startsAt\":" + startsAt
                + ",\"endsAt\":" + endsAt + ",\"showEndsAt\":" + showEndsAt + "}";
    }

    static String texts(String es, String en) {
        return en == null ? "{\"es\":\"" + es + "\"}" : "{\"es\":\"" + es + "\",\"en\":\"" + en + "\"}";
    }

    static String iso(long offsetSeconds) { return "\"" + Instant.now().plusSeconds(offsetSeconds) + "\""; }

    MvcTestResult putTenant(String json) { return api.put(admin, URI, json); }

    MvcTestResult publicState(String host, String lang) {
        var req = mvc.get().uri("/api/public/site/maintenance").header("Host", host);
        if (lang != null) req = req.header("Accept-Language", lang);
        return req.exchange();
    }

    String platformUri(UUID id) { return "/api/platform/tenants/" + id + "/maintenance"; }

    MvcTestResult platformPut(UUID id, String json) {
        return mvc.put().uri(platformUri(id)).header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    MvcTestResult platformGet(UUID id) {
        return mvc.get().uri(platformUri(id)).header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + root).exchange();
    }

    @Test
    void withoutRowEverythingIsOffAndThePublicStateIsInactiveAndNeverCached() {
        var g = api.get(admin, URI);
        assertThat(g).hasStatusOk();
        assertThat(g).bodyJson().extractingPath("$.enabled").isEqualTo(false);
        assertThat(g).bodyJson().extractingPath("$.active").isEqualTo(false);
        assertThat(g).bodyJson().extractingPath("$.platformHold").isEqualTo(false);
        assertThat(g).bodyJson().extractingPath("$.startsAt").isNull();
        var pub = publicState(t.host(), null);
        assertThat(pub).hasStatusOk();
        assertThat(pub.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(pub).bodyJson().extractingPath("$.active").isEqualTo(false);
    }

    @Test
    void enablingServesTheLocalizedTextsToAnonymousVisitorsWithFallback() {
        var r = putTenant(body(true, texts("Cerrado", "Closed"), texts("Volvemos **pronto**", "Back soon"), "null", "null", false));
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.title.en").isEqualTo("Closed");

        var es = publicState(t.host(), "es");
        assertThat(es).hasStatusOk();
        assertThat(es).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(es).bodyJson().extractingPath("$.title").isEqualTo("Cerrado");
        assertThat(es).bodyJson().extractingPath("$.message").isEqualTo("Volvemos **pronto**");
        assertThat(es).bodyJson().extractingPath("$.endsAt").isNull();
        var en = publicState(t.host(), "en-US,en;q=0.9");
        assertThat(en).bodyJson().extractingPath("$.title").isEqualTo("Closed");
        assertThat(en).bodyJson().extractingPath("$.message").isEqualTo("Back soon");
        // idioma no soportado o ausente: respaldo al idioma por defecto de la institución
        assertThat(publicState(t.host(), "fr")).bodyJson().extractingPath("$.title").isEqualTo("Cerrado");
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.title").isEqualTo("Cerrado");
    }

    @Test
    void aLocaleWithoutTextFallsBackToTheDefaultLocaleText() {
        assertThat(putTenant(body(true, texts("Solo español", null), texts("Mensaje", null), "null", "null", false))).hasStatusOk();
        assertThat(publicState(t.host(), "en")).bodyJson().extractingPath("$.title").isEqualTo("Solo español");
    }

    @Test
    void endsAtIsPublishedOnlyWhenShowEndsAtIsOn() {
        String ends = iso(7200);
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), "null", ends, false))).hasStatusOk();
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.endsAt").isNull();
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), "null", ends, true))).hasStatusOk();
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.endsAt").isNotNull();
    }

    @Test
    void windowRulesAreAppliedToThePublicState() {
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), iso(3600), "null", false))).hasStatusOk();
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.active").isEqualTo(false);   // aún no empieza
        var past = putTenant(body(true, texts("T", null), texts("M", null), iso(-7200), iso(-3600), false));
        assertThat(past).hasStatusOk();
        assertThat(past).bodyJson().extractingPath("$.active").isEqualTo(false);                         // vencida aunque enabled
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.active").isEqualTo(false);
    }

    /** El público recibe la ventana cruda para recalcular {@code active} con su propio reloj (el BFF cachea 60 s). */
    @Test
    void thePublicStateCarriesTheRawWindowAndNothingElse() {
        var none = publicState(t.host(), null);
        assertThat(none).bodyJson().extractingPath("$.window.hold").isEqualTo(false);
        assertThat(none).bodyJson().extractingPath("$.window.enabled").isEqualTo(false);
        assertThat(none).bodyJson().extractingPath("$.window.startsAt").isNull();
        assertThat(none).bodyJson().extractingPath("$.window.endsAt").isNull();

        String starts = "\"2099-01-01T10:00:00Z\"";
        String ends = "\"2099-01-01T12:00:00Z\"";
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), starts, ends, false))).hasStatusOk();
        var scheduled = publicState(t.host(), null);
        assertThat(scheduled).bodyJson().extractingPath("$.active").isEqualTo(false);
        assertThat(scheduled).bodyJson().extractingPath("$.endsAt").isNull();                   // el fin público sigue sujeto a showEndsAt
        assertThat(scheduled).bodyJson().extractingPath("$.window.enabled").isEqualTo(true);
        assertThat(scheduled).bodyJson().extractingPath("$.window.startsAt").isEqualTo("2099-01-01T10:00:00Z");
        assertThat(scheduled).bodyJson().extractingPath("$.window.endsAt").isEqualTo("2099-01-01T12:00:00Z");
        // los textos del estado ya resueltos, para pintar la pantalla si el reloj del frontend la activa antes de refrescar
        assertThat(scheduled).bodyJson().extractingPath("$.title").isEqualTo("T");
        assertThat(scheduled).bodyJson().extractingPath("$.window").asMap().containsOnlyKeys("hold", "enabled", "startsAt", "endsAt");

        // apagado: las fechas guardadas no se exponen
        assertThat(putTenant(body(false, texts("T", null), texts("M", null), starts, ends, false))).hasStatusOk();
        var off = publicState(t.host(), null);
        assertThat(off).bodyJson().extractingPath("$.window.enabled").isEqualTo(false);
        assertThat(off).bodyJson().extractingPath("$.window.startsAt").isNull();
        assertThat(off).bodyJson().extractingPath("$.window.endsAt").isNull();

        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"x\"}")).hasStatusOk();
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.window.hold").isEqualTo(true);
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$").asMap()
                .containsOnlyKeys("active", "title", "message", "endsAt", "window");
    }

    @Test
    void anIncoherentWindowIsRejectedWith422() {
        String a = iso(3600);
        var same = putTenant(body(true, texts("T", null), texts("M", null), a, a, false));
        assertThat(same).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), iso(7200), iso(3600), false))).hasStatus(422);
        assertThat(api.get(admin, URI)).bodyJson().extractingPath("$.enabled").isEqualTo(false);
    }

    @Test
    void invalidTextsAreRejectedWith422() {
        assertThat(putTenant(body(true, texts("T", null), texts("[x](javascript:alert(1))", null), "null", "null", false))).hasStatus(422);
        assertThat(putTenant(body(true, texts("T", null), texts("<b>html</b>", null), "null", "null", false))).hasStatus(422);
        assertThat(putTenant(body(true, texts("T", null), texts("a".repeat(2001), null), "null", "null", false))).hasStatus(422);
        assertThat(putTenant(body(true, texts("T".repeat(201), null), texts("M", null), "null", "null", false))).hasStatus(422);
        assertThat(putTenant(body(true, "{\"es\":\"T\",\"fr\":\"Tt\"}", texts("M", null), "null", "null", false))).hasStatus(422);   // idioma no soportado
        assertThat(putTenant(body(true, "{\"en\":\"T\"}", texts("M", null), "null", "null", false))).hasStatus(422);                  // falta el idioma por defecto
        assertThat(putTenant(body(true, texts("T", null), "{}", "null", "null", false))).hasStatus(422);
        // apagado: los textos pueden estar vacíos
        assertThat(putTenant(body(false, "{}", "{}", "null", "null", false))).hasStatusOk();
        assertThat(api.get(admin, URI)).bodyJson().extractingPath("$.enabled").isEqualTo(false);
    }

    @Test
    void theTenantAdminCannotSwitchOffAPlatformHold() {
        var hold = platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"Pendiente de pago\"}");
        assertThat(hold).hasStatusOk();
        assertThat(hold).bodyJson().extractingPath("$.hold").isEqualTo(true);
        assertThat(hold).bodyJson().extractingPath("$.message").isEqualTo("Pendiente de pago");
        assertThat(platformGet(t.tenantId())).bodyJson().extractingPath("$.hold").isEqualTo(true);

        var g = api.get(admin, URI);
        assertThat(g).bodyJson().extractingPath("$.platformHold").isEqualTo(true);
        assertThat(g).bodyJson().extractingPath("$.platformHoldMessage").isEqualTo("Pendiente de pago");
        assertThat(g).bodyJson().extractingPath("$.active").isEqualTo(true);

        var off = putTenant(body(false, texts("Mis textos", null), texts("Mi mensaje", null), "null", "null", false));
        assertThat(off).hasStatusOk();                                                    // se aceptan los textos, nunca 5xx
        assertThat(off).bodyJson().extractingPath("$.enabled").isEqualTo(false);
        assertThat(off).bodyJson().extractingPath("$.platformHold").isEqualTo(true);
        assertThat(off).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(off).bodyJson().extractingPath("$.title.es").isEqualTo("Mis textos");
        var pub = publicState(t.host(), null);
        assertThat(pub).bodyJson().extractingPath("$.active").isEqualTo(true);
        // la retención fija el motivo: el texto de la institución no lo sustituye
        assertThat(pub).bodyJson().extractingPath("$.message").isEqualTo("Pendiente de pago");

        // al soltar la retención la institución vuelve a su propio estado (apagada)
        assertThat(platformPut(t.tenantId(), "{\"hold\":false}")).hasStatusOk().bodyJson().extractingPath("$.hold").isEqualTo(false);
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.active").isEqualTo(false);
    }

    @Test
    void thePlatformHoldMessageIsUsedWhenTheTenantHasNoTextAndNeutralDefaultsOtherwise() {
        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"Retenida por la plataforma\"}")).hasStatusOk();
        var pub = publicState(t.host(), null);
        assertThat(pub).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(pub).bodyJson().extractingPath("$.message").isEqualTo("Retenida por la plataforma");
        assertThat(pub).bodyJson().extractingPath("$.title").asString().isNotBlank();

        assertThat(platformPut(t.tenantId(), "{\"hold\":true}")).hasStatusOk();
        var neutral = publicState(t.host(), "en");
        assertThat(neutral).bodyJson().extractingPath("$.message").asString().isNotBlank().doesNotStartWith("site.");
        assertThat(neutral).bodyJson().extractingPath("$.title").asString().isNotBlank().doesNotStartWith("site.");
        assertThat(publicState(t.host(), "es")).bodyJson().extractingPath("$.title")
                .isNotEqualTo(TenantApi.json(neutral, "$.title"));
    }

    @Test
    void thePlatformHoldMessageWinsOverTheTenantTextAndHidesTheTenantEnd() {
        // textos y fin visibles que la institución dejó guardados al apagar su mantenimiento
        assertThat(putTenant(body(false, texts("Cerrado", "Closed"), texts("Volvemos", "Back"), "null", iso(7200), true))).hasStatusOk();
        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"Retenida por la plataforma\"}")).hasStatusOk();
        var pub = publicState(t.host(), "es");
        assertThat(pub).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(pub).bodyJson().extractingPath("$.message").isEqualTo("Retenida por la plataforma");
        assertThat(pub).bodyJson().extractingPath("$.title").asString().isNotEqualTo("Cerrado");
        assertThat(pub).bodyJson().extractingPath("$.endsAt").isNull();
        // con la ventana propia también activa, la retención sigue mandando
        assertThat(putTenant(body(true, texts("Cerrado", "Closed"), texts("Volvemos", "Back"), "null", iso(7200), true))).hasStatusOk();
        var both = publicState(t.host(), "es");
        assertThat(both).bodyJson().extractingPath("$.message").isEqualTo("Retenida por la plataforma");
        assertThat(both).bodyJson().extractingPath("$.endsAt").isNull();
    }

    @Test
    void platformPutValidatesTheMessageAndTheTenant() {
        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"[x](javascript:alert(1))\"}")).hasStatus(422);
        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"" + "a".repeat(2001) + "\"}")).hasStatus(422);
        assertThat(platformPut(t.tenantId(), "{\"message\":\"sin hold\"}")).hasStatus(422);
        assertThat(platformGet(UUID.randomUUID())).hasStatus(404);
        assertThat(platformPut(UUID.randomUUID(), "{\"hold\":true}")).hasStatus(404);
    }

    @Test
    void platformEndpointsRequirePlatformAdmin() {
        String uri = platformUri(t.tenantId());
        assertThat(mvc.get().uri(uri).header("Host", PLATFORM_HOST)).hasStatus(401);
        assertThat(mvc.put().uri(uri).header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON).content("{\"hold\":true}")).hasStatus(401);
        assertThat(api.get(admin, uri)).hasStatus(403);
        assertThat(api.put(admin, uri, "{\"hold\":true}")).hasStatus(403);
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.active").isEqualTo(false);
    }

    @Test
    void tenantEndpointsRequireTheMaintenanceManageCapability() {
        api.createUser(admin, "alumna");
        String student = api.login("alumna", "ClaveUser123");
        assertThat(api.get(student, URI)).hasStatus(403);
        assertThat(api.put(student, URI, body(true, texts("T", null), texts("M", null), "null", "null", false))).hasStatus(403);
        assertThat(mvc.get().uri(URI).header("Host", t.host())).hasStatus(401);
    }

    @Test
    void aHoldOnOneInstitutionDoesNotAffectAnother() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("mnt2");
        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"A\"}")).hasStatusOk();
        assertThat(publicState(t.host(), null)).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(publicState(other.host(), null)).bodyJson().extractingPath("$.active").isEqualTo(false);
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, URI)).bodyJson().extractingPath("$.platformHold").isEqualTo(false);
    }

    @Test
    void theCachedStateIsStaleUntilInvalidatedAndEveryWriteInvalidates() {
        UUID id = t.tenantId();
        assertThat(putTenant(body(false, "{}", "{}", "null", "null", false))).hasStatusOk();   // crea la fila
        assertThat(service.stateCached(id).active()).isFalse();

        // cambio por fuera del servicio: la caché sigue con el valor viejo hasta invalidar
        TenantContext.runAs(id, () -> tx.executeWithoutResult(s -> repo.findById(id).orElseThrow().setPlatformHold(true, "x", null)));
        assertThat(service.stateCached(id).active()).isFalse();
        service.invalidate(id);
        assertThat(service.stateCached(id).active()).isTrue();

        // cada escritura (PUT de plataforma y PUT de la institución) invalida
        assertThat(platformPut(id, "{\"hold\":false}")).hasStatusOk();
        assertThat(service.stateCached(id).active()).isFalse();
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), "null", "null", false))).hasStatusOk();
        assertThat(service.stateCached(id).active()).isTrue();
        assertThat(service.stateCached(id).title()).isEqualTo("T");
        assertThat(platformPut(id, "{\"hold\":true}")).hasStatusOk();
        assertThat(putTenant(body(false, texts("T2", null), texts("M", null), "null", "null", false))).hasStatusOk();
        assertThat(service.stateCached(id).title()).isEqualTo("T2");
    }

    @Test
    void changesAreAudited() {
        assertThat(putTenant(body(true, texts("T", null), texts("M", null), "null", "null", false))).hasStatusOk();
        assertThat(platformPut(t.tenantId(), "{\"hold\":true,\"message\":\"m\"}")).hasStatusOk();
        var audit = settings.recentAudit(100);
        assertThat(audit).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("site.maintenance.update");
            assertThat(a.actor()).isEqualTo(t.adminUserId());
            assertThat(a.detail()).contains(t.tenantId().toString());
        });
        assertThat(audit).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("site.maintenance.platform_hold");
            assertThat(a.detail()).contains(t.tenantId().toString()).contains("hold=true");
        });
    }
}
