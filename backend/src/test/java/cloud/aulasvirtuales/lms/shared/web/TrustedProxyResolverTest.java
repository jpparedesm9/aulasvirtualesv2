package cloud.aulasvirtuales.lms.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class TrustedProxyResolverTest {

    private static MockHttpServletRequest req(String remote, String token, String xff, String xfh) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/auth/login");
        r.setRemoteAddr(remote);
        r.setServerName("backend.internal");
        if (token != null) r.addHeader("X-Proxy-Token", token);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        if (xfh != null) r.addHeader("X-Forwarded-Host", xfh);
        return r;
    }

    @Test
    void validTokenTrustsForwardedHeaders() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        MockHttpServletRequest r = req("10.0.0.5", "s3cret", "203.0.113.9", "inst.aulasvirtuales.cloud");
        assertThat(res.clientIp(r)).isEqualTo("203.0.113.9");
        assertThat(res.host(r)).isEqualTo("inst.aulasvirtuales.cloud");
    }

    @Test
    void validTokenWithListTakesFirstEntry() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        assertThat(res.clientIp(req("10.0.0.5", "s3cret", "203.0.113.9, 10.0.0.5", null))).isEqualTo("203.0.113.9");
    }

    @Test
    void wrongTokenFallsBackToHopLogic() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        MockHttpServletRequest r = req("10.0.0.5", "nope", "203.0.113.9", "inst.aulasvirtuales.cloud");
        assertThat(res.clientIp(r)).isEqualTo("10.0.0.5");
        assertThat(res.host(r)).isEqualTo("backend.internal");
    }

    @Test
    void blankConfiguredTokenNeverTrustsHeader() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(1, ""));
        assertThat(res.clientIp(req("10.0.0.5", "", "a, b", null))).isEqualTo("b");   // lógica de saltos
        assertThat(res.host(req("10.0.0.5", "", null, "x"))).isEqualTo("backend.internal");
    }

    @Test
    void validTokenWithoutForwardedHostUsesServerName() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        assertThat(res.host(req("10.0.0.5", "s3cret", null, null))).isEqualTo("backend.internal");
    }
}
