package cloud.aulasvirtuales.lms.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private final Messages messages = mock(Messages.class);
    private final RateLimitFilter filter = new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1));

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
}
