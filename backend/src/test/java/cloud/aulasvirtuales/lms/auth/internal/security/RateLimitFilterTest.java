package cloud.aulasvirtuales.lms.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.web.ProxyProperties;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private final Messages messages = mock(Messages.class);
    private final RateLimitFilter filter = new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1), new TrustedProxyResolver(new ProxyProperties(1, "")));

    private int post(String requestUri, String servletPath) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", requestUri);
        req.setServletPath(servletPath);
        req.addHeader("X-Forwarded-For", "198.51.100.7");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> { };
        filter.doFilter(req, res, chain);
        return res.getStatus();
    }

    @Test
    void secondLoginIsRateLimited() throws Exception {
        assertThat(post("/api/auth/login", "/api/auth/login")).isEqualTo(200);
        assertThat(post("/api/auth/login", "/api/auth/login")).isEqualTo(429);
    }

    @Test
    void percentEncodedPathCountsAgainstTheSameLimit() throws Exception {
        assertThat(post("/api/auth/login", "/api/auth/login")).isEqualTo(200);
        // /api/auth/%6Cogin se decodifica a /api/auth/login: no debe eludir el contador
        assertThat(post("/api/auth/%6Cogin", "/api/auth/login")).isEqualTo(429);
    }

    @Test
    void percentEncodedPathAloneIsLimitedToo() throws Exception {
        assertThat(post("/api/auth/%6Cogin", "/api/auth/login")).isEqualTo(200);
        assertThat(post("/api/auth/%6Cogin", "/api/auth/login")).isEqualTo(429);
    }

    private static MockHttpServletRequest withXff(String remote, String... xffValues) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
        req.setRemoteAddr(remote);
        for (String v : xffValues) req.addHeader("X-Forwarded-For", v);
        return req;
    }

    @Test
    void zeroHopsIgnoresForwardedHeaderAndUsesSocketAddress() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "spoofed"), 0)).isEqualTo("10.0.0.1");
    }

    @Test
    void oneHopTakesTheRightmostEntry() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "a, b"), 1)).isEqualTo("b");
    }

    @Test
    void twoHopsSkipTheClientSuppliedPrefix() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "spoof, client, lb"), 2)).isEqualTo("client");
    }

    @Test
    void shortOrMissingChainFallsBackToSocketAddress() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "only"), 2)).isEqualTo("10.0.0.1");
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1"), 1)).isEqualTo("10.0.0.1");
    }

    @Test
    void repeatedHeaderLinesAreTreatedAsOneChain() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "spoof", "client"), 1)).isEqualTo("client");
    }

    @Test
    void platformStorageActionsAreLimitedToTenPerMinute() throws Exception {
        String path = "/api/platform/settings/storage/test";
        for (int i = 0; i < 10; i++) assertThat(post(path, path)).isEqualTo(200);
        assertThat(post(path, path)).isEqualTo(429);
    }

    @Test
    void platformBunnyTestIsLimitedToTenPerMinute() throws Exception {
        String path = "/api/platform/settings/bunny/test";
        for (int i = 0; i < 10; i++) assertThat(post(path, path)).isEqualTo(200);
        assertThat(post(path, path)).isEqualTo(429);
    }
}
