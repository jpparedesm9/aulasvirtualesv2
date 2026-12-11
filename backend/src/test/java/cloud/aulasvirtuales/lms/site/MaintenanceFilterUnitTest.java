package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceFilter;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceService;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** El filtro de mantenimiento sin contexto de Spring: coste en el camino feliz y exenciones de ruta sin trucos. */
class MaintenanceFilterUnitTest {

    final UUID tenant = UUID.randomUUID();
    final UUID user = UUID.randomUUID();
    MaintenanceService service = mock(MaintenanceService.class);
    Permissions permissions = mock(Permissions.class);
    MaintenanceFilter filter;

    @BeforeEach
    void setUp() {
        Messages messages = mock(Messages.class);
        when(messages.get(anyString(), any(Object[].class))).thenReturn("x");
        filter = new MaintenanceFilter(service, permissions, new ProblemAdvice(messages));
        TenantContext.set(tenant);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(
                new AuthenticatedPrincipal(user, tenant, AuthenticatedPrincipal.Kind.USER, "es"), null));
        when(service.stateCached(any(UUID.class), any())).thenReturn(new SiteMaintenanceState(true, "T", "M", null, false));
        when(service.isActive(tenant)).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    /** Estado HTTP; 200 cuando la petición llegó al resto de la cadena. */
    int status(String uri) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();
        filter.doFilter(req, res, (rq, rs) -> passed.incrementAndGet());
        return passed.get() > 0 ? 200 : res.getStatus();
    }

    @Test
    void whenNotActiveItNeverRendersTheState() throws Exception {
        when(service.isActive(tenant)).thenReturn(false);
        assertThat(status("/api/tenant/me/courses")).isEqualTo(200);
        verify(service, never()).stateCached(any(UUID.class), any());
        verify(service, never()).stateCached(any(UUID.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/health", "/actuator/", "/api/public/site/home", "/api/auth/login", "/.well-known/jwks.json",
            "/internal/x", "/api/webhooks/video-service"})
    void exemptPathsPassWhileActive(String uri) throws Exception {
        assertThat(status(uri)).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuatorx", "/actuator-secret/x", "/actuators/health", "/api/publicx/x", "/api/authx/login", "/internal", "/api/tenant/me/courses"})
    void prefixLookalikesAreNotExempt(String uri) throws Exception {
        assertThat(status(uri)).isEqualTo(503);
    }

    /** Un prefijo exento no debe servir para colar una ruta protegida con segmentos de punto, `;`, `%` o `//`. */
    @ParameterizedTest
    @ValueSource(strings = {"/api/public/../tenant/me/courses", "/api/public/%2e%2e/tenant/me/courses", "/api/public/%2E%2E/tenant/me/courses",
            "/api/auth/..;/tenant/me/courses", "/api/..;/x", "/api/public/;/../tenant/me/courses", "/api/public//../tenant/me/courses",
            "//api/public/site/home", "/api//public/site/home", "/actuator/../api/tenant/me/courses", "/api/webhooks/./../tenant/me/courses",
            "/api/public/site/..", "/api/public/%2fsite"})
    void pathTricksDoNotBypassMaintenance(String uri) throws Exception {
        assertThat(status(uri)).isEqualTo(503);
    }

    @Test
    void platformSessionsAndMissingTenantAreNeverBlocked() throws Exception {
        TenantContext.clear();
        assertThat(status("/api/tenant/me/courses")).isEqualTo(200);
        TenantContext.set(TenantContext.PLATFORM);
        assertThat(status("/api/tenant/me/courses")).isEqualTo(200);
    }
}
