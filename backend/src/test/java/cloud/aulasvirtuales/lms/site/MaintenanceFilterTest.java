package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import cloud.aulasvirtuales.lms.auth.internal.security.RateLimitFilter;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantContextFilter;
import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.annotation.OrderUtils;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** El modo mantenimiento responde 503 a la API autenticada, con las exenciones de la spec §6. */
class MaintenanceFilterTest extends AbstractIntegrationTest {

    static final String PLATFORM_HOST = "aulasvirtuales.cloud";
    static final String COURSES = "/api/tenant/me/courses";
    static final String MAINT = "/api/tenant/site/maintenance";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired cloud.aulasvirtuales.lms.site.internal.MaintenanceService service;
    @Autowired Map<String, FilterRegistrationBean<?>> registrations;
    @Autowired DelegatingFilterProxyRegistrationBean securityFilterChainRegistration;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String student;
    String studentRefresh;
    String root;

    @BeforeEach
    void setUp() throws Exception {
        t = fixtures.provision("mflt");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        api.createUser(admin, "alumna");
        MvcTestResult l = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"alumna\",\"password\":\"ClaveUser123\"}").exchange();
        student = TenantApi.json(l, "$.accessToken");
        studentRefresh = TenantApi.json(l, "$.refreshToken");
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
    }

    String on(String endsAt) {
        return "{\"enabled\":true,\"title\":{\"es\":\"Cerrado\",\"en\":\"Closed\"},\"message\":{\"es\":\"Volvemos pronto\",\"en\":\"Back soon\"},"
                + "\"startsAt\":null,\"endsAt\":" + endsAt + ",\"showEndsAt\":false}";
    }

    void enable(String endsAt) {
        assertThat(api.put(admin, MAINT, on(endsAt))).hasStatusOk();
    }

    @Test
    void aStudentGets503WithProblemJsonAndRetryAfter300WhenThereIsNoEnd() {
        enable("null");
        MvcTestResult r = api.get(student, COURSES);
        assertThat(r).hasStatus(503);
        assertThat(r.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("300");
        // ni el navegador ni un proxy deben guardar el 503: al terminar el mantenimiento la siguiente petición tiene que llegar
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("MAINTENANCE");
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo(503);
        assertThat(r).bodyJson().extractingPath("$.title").isEqualTo("Cerrado");
        assertThat(r).bodyJson().extractingPath("$.detail").isEqualTo("Volvemos pronto");
    }

    @Test
    void theTextsFollowAcceptLanguage() {
        enable("null");
        MvcTestResult r = mvc.get().uri(COURSES).header("Host", t.host()).header("Authorization", "Bearer " + student)
                .header("Accept-Language", "en").exchange();
        assertThat(r).hasStatus(503);
        assertThat(r).bodyJson().extractingPath("$.title").isEqualTo("Closed");
        assertThat(r).bodyJson().extractingPath("$.detail").isEqualTo("Back soon");
    }

    @Test
    void retryAfterIsDerivedFromTheRealEndEvenWhenItIsNotShown() {
        long secs = 7200;
        enable("\"" + Instant.now().plusSeconds(secs) + "\"");
        long retry = Long.parseLong(api.get(student, COURSES).getResponse().getHeader("Retry-After"));
        assertThat(retry).isPositive().isBetween(secs - 60, secs);
    }

    @Test
    void theAdministratorWithBypassKeepsWorking() {
        enable("null");
        assertThat(api.get(admin, COURSES)).hasStatusOk();
        assertThat(api.get(admin, MAINT)).hasStatusOk();
    }

    @Test
    void publicEndpointsAndTheSessionFlowAreNeverBlocked() {
        enable("null");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk();
        var pub = mvc.get().uri("/api/public/site/maintenance").header("Host", t.host()).exchange();
        assertThat(pub).hasStatusOk();
        assertThat(pub).bodyJson().extractingPath("$.active").isEqualTo(true);
        assertThat(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"alumna\",\"password\":\"ClaveUser123\"}")).hasStatusOk();
        assertThat(api.get(student, "/api/auth/me")).hasStatusOk();
        MvcTestResult refreshed = mvc.post().uri("/api/auth/refresh").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + studentRefresh + "\"}").exchange();
        assertThat(refreshed).hasStatusOk();
        String newRefresh = TenantApi.json(refreshed, "$.refreshToken");
        assertThat(mvc.post().uri("/api/auth/logout").header("Host", t.host()).header("Authorization", "Bearer " + student)
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + newRefresh + "\"}")).hasStatus(204);
    }

    @Test
    void anotherInstitutionIsUnaffected() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("mflt2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        otherApi.createUser(otherAdmin, "alumno");
        String otherStudent = otherApi.login("alumno", "ClaveUser123");
        enable("null");
        assertThat(api.get(student, COURSES)).hasStatus(503);
        assertThat(otherApi.get(otherStudent, COURSES)).hasStatusOk();
    }

    @Test
    void aPlatformHoldAlsoBlocks() {
        assertThat(api.get(student, COURSES)).hasStatusOk();
        assertThat(mvc.put().uri("/api/platform/tenants/" + t.tenantId() + "/maintenance").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content("{\"hold\":true,\"message\":\"Pendiente\"}"))
                .hasStatusOk();
        MvcTestResult r = api.get(student, COURSES);
        assertThat(r).hasStatus(503);
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("MAINTENANCE");
        assertThat(r).bodyJson().extractingPath("$.detail").isEqualTo("Pendiente");
        assertThat(api.get(admin, COURSES)).hasStatusOk();
    }

    @Test
    void aPlatformHoldShowsItsMessageAndDefaultRetryEvenWithStaleTenantTextsAndEnd() {
        String ends = "\"" + java.time.Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS) + "\"";
        // la institución tuvo su propio mantenimiento con fin y lo apagó: los textos y el fin quedan guardados
        assertThat(api.put(admin, MAINT, on(ends).replace("\"enabled\":true", "\"enabled\":false"))).hasStatusOk();
        assertThat(mvc.put().uri("/api/platform/tenants/" + t.tenantId() + "/maintenance").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content("{\"hold\":true,\"message\":\"Pendiente\"}"))
                .hasStatusOk();
        MvcTestResult r = api.get(student, COURSES);
        assertThat(r).hasStatus(503);
        assertThat(r).bodyJson().extractingPath("$.detail").isEqualTo("Pendiente");
        assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("300");
    }

    @Test
    void switchingOffLetsTheNextRequestThrough() {
        enable("null");
        assertThat(api.get(student, COURSES)).hasStatus(503);
        assertThat(api.put(admin, MAINT, "{\"enabled\":false,\"title\":{},\"message\":{},\"startsAt\":null,\"endsAt\":null,\"showEndsAt\":false}"))
                .hasStatusOk();
        service.invalidate(t.tenantId());
        assertThat(api.get(student, COURSES)).hasStatusOk();
    }

    @Test
    void aPlatformSessionPassesAndRequestsWithoutTenantAreNotTouched() {
        enable("null");
        // sin tenant (host de plataforma): no actúa
        assertThat(mvc.get().uri("/api/platform/tenants/" + t.tenantId() + "/maintenance").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root)).hasStatusOk();
        // sesión de plataforma sobre el host de la institución: no es 503
        MvcTestResult r = mvc.get().uri(COURSES).header("Host", t.host()).header("Authorization", "Bearer " + root).exchange();
        assertThat(r.getResponse().getStatus()).isNotEqualTo(503);
    }

    @Test
    void anonymousRequestsOnProtectedPathsAreStill401() {
        enable("null");
        assertThat(mvc.get().uri(COURSES).header("Host", t.host())).hasStatus(401);
    }

    /**
     * Orden relativo real: el contexto de institución y el límite de tasa van antes de la cadena de Spring Security, y el filtro de
     * mantenimiento después de ella (necesita al principal autenticado); no depende de un número fijo.
     */
    @Test
    void theFilterRunsAfterTheTenantAndSecurityFilters() {
        FilterRegistrationBean<?> mine = registrations.get("maintenanceFilterRegistration");
        assertThat(mine).isNotNull();
        int security = securityFilterChainRegistration.getOrder();
        Integer tenant = OrderUtils.getOrder(TenantContextFilter.class);
        Integer rateLimit = OrderUtils.getOrder(RateLimitFilter.class);
        assertThat(tenant).isNotNull();
        assertThat(rateLimit).isNotNull();
        assertThat(tenant).isLessThan(security);
        assertThat(rateLimit).isLessThan(security);
        assertThat(security).isLessThan(mine.getOrder());
    }
}
