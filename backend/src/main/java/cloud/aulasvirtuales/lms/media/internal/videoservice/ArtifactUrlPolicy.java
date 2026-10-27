package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.VideoServiceException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Qué URLs de artefactos del análisis se pueden descargar (anti-SSRF; spec VIDEO_SERVICE §7.10). La URL llega en la respuesta del
 * servicio y su cuerpo acaba guardado y servido a los docentes, así que se valida ANTES de cualquier petición:
 * <ul>
 *   <li>(a) {@code https} a un host con nombre (nunca una IP literal) cuyas direcciones resueltas son TODAS públicas (ni loopback, ni enlace
 *       local, ni privadas, ni únicas locales, ni multidifusión, ni «cualquiera», ni CGNAT/reservadas); o</li>
 *   <li>(b) el mismo origen (esquema, host y puerto) que la URL de la API o de la entrega configuradas por el superadministrador: solo aquí
 *       se admite {@code http} (el validador de ajustes solo lo deja en loopback: los falsos de desarrollo y pruebas).</li>
 * </ul>
 * Riesgo residual (DNS rebinding): el {@code HttpClient} del JDK no permite fijar la conexión a la dirección validada sin romper SNI/TLS,
 * así que se valida justo antes de la petición y el cliente vuelve a resolver. La caché de {@code InetAddress} de la JVM (30 s por defecto)
 * suele devolverle la misma respuesta ya validada; un servidor DNS hostil con TTL 0 y caché desactivada aún podría colar otra dirección
 * entre la validación y la conexión. Mitiga: sin redirecciones, sin credenciales, tope de bytes y la URL viene del gateway autenticado.
 */
final class ArtifactUrlPolicy {

    /** Resolución de nombres (costura para pruebas). */
    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final Pattern IPV4_LITERAL = Pattern.compile("^[0-9.]+$");

    private ArtifactUrlPolicy() { }

    /** URI ya validada o {@link VideoServiceException} con código y mensaje fijos (sin la URL). */
    static URI check(VideoServiceConfig c, String url, Resolver resolver) {
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid();
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        String host = u.getHost();
        if (!(scheme.equals("https") || scheme.equals("http")) || host == null || host.isEmpty() || u.getRawUserInfo() != null) throw invalid();
        String origin = origin(scheme, host, u.getPort());
        if (origin.equals(configuredOrigin(c.apiBaseUrl())) || origin.equals(configuredOrigin(c.deliveryBaseUrl()))) return u;
        if (!scheme.equals("https")) throw rejected();
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") || h.contains(":") || IPV4_LITERAL.matcher(h).matches()) throw rejected();
        InetAddress[] all;
        try {
            all = resolver.resolve(h);
        } catch (UnknownHostException e) {
            throw new VideoServiceException(0, "NETWORK_ERROR", "no se pudo resolver el host de un artefacto del análisis");
        }
        if (all == null || all.length == 0) throw new VideoServiceException(0, "NETWORK_ERROR", "no se pudo resolver el host de un artefacto del análisis");
        for (InetAddress a : all) if (!isPublic(a)) throw rejected();
        return u;
    }

    static boolean isPublic(InetAddress a) {
        if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isAnyLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if (b0 == 0 || b0 >= 240) return false;                          // «esta red», reservadas y difusión
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return false;            // CGNAT 100.64/10
            if (b0 == 192 && b1 == 0 && (b[2] & 0xff) == 0) return false;    // 192.0.0/24
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false;           // bancos de pruebas 198.18/15
            return true;
        }
        if (a instanceof Inet6Address) {
            if ((b[0] & 0xfe) == 0xfc) return false;                         // únicas locales fc00::/7
            if ((b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0xc0) return false; // site-local antiguas fec0::/10
            boolean mapped = true;                                           // ::ffff:a.b.c.d → se juzga la IPv4
            for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try {
                    return isPublic(InetAddress.getByAddress(new byte[]{b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static String configuredOrigin(String base) {
        if (base == null || base.isEmpty()) return null;
        try {
            URI u = URI.create(base);
            if (u.getScheme() == null || u.getHost() == null) return null;
            return origin(u.getScheme().toLowerCase(Locale.ROOT), u.getHost(), u.getPort());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String origin(String scheme, String host, int port) {
        int p = port >= 0 ? port : scheme.equals("https") ? 443 : 80;
        return scheme + "://" + host.toLowerCase(Locale.ROOT) + ":" + p;
    }

    private static VideoServiceException invalid() {
        return new VideoServiceException(0, "ARTIFACT_URL_INVALID", "la URL de un artefacto del análisis no es válida");
    }

    private static VideoServiceException rejected() {
        return new VideoServiceException(0, "ARTIFACT_URL_REJECTED", "la URL de un artefacto del análisis no está permitida");
    }
}
