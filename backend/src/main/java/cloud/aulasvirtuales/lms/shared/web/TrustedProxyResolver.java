package cloud.aulasvirtuales.lms.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import org.springframework.stereotype.Component;

/** IP y host del cliente real: por token del BFF (X-Proxy-Token) o, si no, por número de saltos de confianza. */
@Component
public class TrustedProxyResolver {

    public static final String TOKEN_HEADER = "X-Proxy-Token";

    private final ProxyProperties props;

    public TrustedProxyResolver(ProxyProperties props) {
        this.props = props;
    }

    public boolean isTrustedProxy(HttpServletRequest req) {
        if (!props.hasToken()) return false;
        String presented = req.getHeader(TOKEN_HEADER);
        if (presented == null) return false;
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), props.token().getBytes(StandardCharsets.UTF_8));
    }

    public String clientIp(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            List<String> chain = forwardedFor(req);
            if (!chain.isEmpty()) return chain.get(0);   // el BFF envía una sola IP; con lista, la primera es la suya
        }
        return clientIpByHops(req, props.trustedHops());
    }

    public String host(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            String h = req.getHeader("X-Forwarded-Host");
            if (h != null && !h.isBlank()) return h.split(",")[0].trim();
        }
        return req.getServerName();
    }

    /**
     * IP del cliente tras {@code trustedHops} proxies de confianza. Cada proxy añade (a la derecha) la IP de quien le
     * habló, así que solo las últimas {@code trustedHops} entradas son fiables: se toma la de índice {@code size - hops}.
     * Con 0 saltos, o si la cadena es más corta de lo esperado, se usa la IP del socket.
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
