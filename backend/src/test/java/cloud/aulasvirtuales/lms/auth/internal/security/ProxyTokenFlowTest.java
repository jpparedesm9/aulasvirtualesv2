package cloud.aulasvirtuales.lms.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.internal.repo.RefreshTokenRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Cadena completa con {@code forward-headers-strategy=none}: solo {@code TrustedProxyResolver} interpreta
 * X-Forwarded-For / X-Forwarded-Host (token del BFF o, sin token, saltos de confianza; en test {@code trusted-hops=1}).
 */
class ProxyTokenFlowTest extends AbstractIntegrationTest {

    private static final String TOKEN = "test-proxy-token";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired RefreshTokenRepository refreshTokens;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("pxy"); }

    private MvcTestResult login(String host, String token, String forwardedHost, String forwardedFor) {
        var req = mvc.post().uri("/api/auth/login").header("Host", host)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword()));
        if (token != null) req = req.header("X-Proxy-Token", token);
        if (forwardedHost != null) req = req.header("X-Forwarded-Host", forwardedHost);
        if (forwardedFor != null) req = req.header("X-Forwarded-For", forwardedFor);
        return req.exchange();
    }

    private String storedIp() {
        return TenantContext.runAs(t.tenantId(), () ->
                refreshTokens.findFirstByUserIdOrderByCreatedAtDesc(t.adminUserId()).orElseThrow().getIp());
    }

    @Test
    void validTokenResolvesTenantFromForwardedHostWhenHostHeaderIsInternal() {
        assertThat(login("backend.internal", TOKEN, t.host(), null)).hasStatusOk();
    }

    @Test
    void wrongTokenIgnoresForwardedHostAndAnswersTenantNotFound() {
        assertThat(login("backend.internal", "wrong", t.host(), null)).hasStatus(404);
    }

    @Test
    void missingTokenIgnoresForwardedHostAndAnswersTenantNotFound() {
        assertThat(login("backend.internal", null, t.host(), null)).hasStatus(404);
    }

    @Test
    void withoutTokenTenantResolvesFromHostHeaderLikeBehindCaddy() {
        assertThat(login(t.host(), null, null, null)).hasStatusOk();
    }

    @Test
    void validTokenStoresForwardedForIpInRefreshToken() {
        assertThat(login(t.host(), TOKEN, null, "203.0.113.9")).hasStatusOk();
        assertThat(storedIp()).isEqualTo("203.0.113.9");
    }

    @Test
    void validTokenTakesFirstForwardedForEntry() {
        assertThat(login(t.host(), TOKEN, null, "203.0.113.9, 10.0.0.5")).hasStatusOk();
        assertThat(storedIp()).isEqualTo("203.0.113.9");
    }

    @Test
    void wrongTokenUsesRightmostForwardedForEntryByTrustedHops() {
        // trusted-hops=1 en test: solo la última entrada (añadida por el proxy de confianza) es fiable; la primera es del cliente
        assertThat(login(t.host(), "wrong", null, "198.51.100.66, 203.0.113.9")).hasStatusOk();
        assertThat(storedIp()).isEqualTo("203.0.113.9");
    }

    @Test
    void withoutForwardedForAndWithoutTokenStoresSocketAddress() {
        assertThat(login(t.host(), null, null, null)).hasStatusOk();
        assertThat(storedIp()).isEqualTo("127.0.0.1");
    }

    @Test
    void meExposesCapabilitiesAndPublicTenantExposesStorage() throws Exception {
        String body = login(t.host(), TOKEN, null, "203.0.113.9").getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", t.host()).header("Authorization", "Bearer " + token).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.capabilities").asArray().contains("tenant:theme:manage", "users:manage");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host()).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.storage.uploadOrigin").asString().startsWith("http");
    }
}
