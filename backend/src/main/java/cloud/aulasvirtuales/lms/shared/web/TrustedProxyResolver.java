package cloud.aulasvirtuales.lms.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Class: TrustedProxyResolver
 *
 * IP and host of the real client: by the BFF token (X-Proxy-Token) or, failing that, by the number of trusted hops. It is the only accepted way to
 * read the X-Forwarded-* headers: a request without a valid token cannot forge its IP or its host. The IP feeds the request limit
 * and the institution resolution by host. Configuration: {@link ProxyProperties}.
 */
@Component
public class TrustedProxyResolver {

    public static final String TOKEN_HEADER = "X-Proxy-Token";

    private final ProxyProperties props;

    public TrustedProxyResolver(ProxyProperties props) {
        this.props = props;
    }

    /**
     * Function: isTrustedProxy
     *
     * Constant-time comparison of the presented token with the configured one.
     *
     * Parameters:
     *
     *    req - Incoming request.
     *
     * Returns:
     *
     *    true if a token is configured and the request presents the same one in X-Proxy-Token.
     */
    public boolean isTrustedProxy(HttpServletRequest req) {
        if (!props.hasToken()) return false;
        String presented = req.getHeader(TOKEN_HEADER);
        if (presented == null) return false;
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), props.token().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Function: clientIp
     *
     * Parameters:
     *
     *    req - Incoming request.
     *
     * Returns:
     *
     *    With a valid token and X-Forwarded-For present, the first IP of the chain; otherwise, the one computed by trusted hops
     *    ({@link #clientIpByHops(HttpServletRequest, int)}).
     */
    public String clientIp(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            List<String> chain = forwardedFor(req);
            if (!chain.isEmpty()) return chain.get(0);   // the BFF sends a single IP; with a list, the first is its own
        }
        return clientIpByHops(req, props.trustedHops());
    }

    /**
     * Function: host
     *
     * Parameters:
     *
     *    req - Incoming request.
     *
     * Returns:
     *
     *    With a valid token and a non-empty X-Forwarded-Host, its first value; otherwise, the server name of the request itself.
     */
    public String host(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            String h = req.getHeader("X-Forwarded-Host");
            if (h != null && !h.isBlank()) return h.split(",")[0].trim();
        }
        return req.getServerName();
    }

    /**
     * Function: clientIpByHops
     *
     * Client IP after {@code trustedHops} trusted proxies. Each proxy appends (on the right) the IP of whoever
     * talked to it, so only the last {@code trustedHops} entries are reliable: the one at index {@code size - hops} is taken.
     * With 0 hops, or if the chain is shorter than expected, the socket IP is used.
     */
    public static String clientIpByHops(HttpServletRequest req, int trustedHops) {
        if (trustedHops <= 0) return req.getRemoteAddr();
        List<String> chain = forwardedFor(req);
        int idx = chain.size() - trustedHops;
        return idx >= 0 ? chain.get(idx) : req.getRemoteAddr();
    }

    private static List<String> forwardedFor(HttpServletRequest req) {
        Enumeration<String> headers = req.getHeaders("X-Forwarded-For");
        List<String> chain = new ArrayList<>();
        while (headers != null && headers.hasMoreElements()) {
            for (String part : headers.nextElement().split(",")) {
                String ip = part.trim();
                if (!ip.isEmpty()) chain.add(ip);
            }
        }
        return chain;
    }
}
