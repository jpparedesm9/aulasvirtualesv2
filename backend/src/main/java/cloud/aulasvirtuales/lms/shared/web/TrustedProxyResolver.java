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
 * IP y host del cliente real: por token del BFF (X-Proxy-Token) o, si no, por número de saltos de confianza. Es la única vía aceptada para
 * leer las cabeceras X-Forwarded-*: una petición sin token válido no puede falsear su IP ni su host. La IP alimenta el límite de peticiones
 * y la resolución de institución por host. Configuración: {@link ProxyProperties}.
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
     * Comparación en tiempo constante del token presentado con el configurado.
     *
     * Parameters:
     *
     *    req - Petición entrante.
     *
     * Returns:
     *
     *    true si hay token configurado y la petición presenta el mismo en X-Proxy-Token.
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
     *    req - Petición entrante.
     *
     * Returns:
     *
     *    Con token válido y X-Forwarded-For presente, la primera IP de la cadena; en otro caso, la calculada por saltos de confianza
     *    ({@link #clientIpByHops(HttpServletRequest, int)}).
     */
    public String clientIp(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            List<String> chain = forwardedFor(req);
            if (!chain.isEmpty()) return chain.get(0);   // el BFF envía una sola IP; con lista, la primera es la suya
        }
        return clientIpByHops(req, props.trustedHops());
    }

    /**
     * Function: host
     *
     * Parameters:
     *
     *    req - Petición entrante.
     *
     * Returns:
     *
     *    Con token válido y X-Forwarded-Host no vacío, su primer valor; en otro caso, el nombre de servidor de la propia petición.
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
