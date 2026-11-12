package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Documento de descubrimiento OIDC de un proveedor. {@link #metadata} lo guarda una hora (lo usa el ingreso);
 * {@link #fetch} siempre pregunta al proveedor (lo usa el botón «Probar» de los ajustes).
 */
@Component
public class OidcDiscovery {

    /** El proveedor no respondió, respondió mal o el documento está incompleto. Su mensaje nunca lleva secretos. */
    public static class DiscoveryException extends RuntimeException {
        public DiscoveryException(String message) { super(message); }

        public DiscoveryException(String message, Throwable cause) { super(message, cause); }
    }

    /** Vida del documento en caché (Global Constraints: descubrimiento y JWKS en caché 1 h). */
    static final Duration CACHE_TTL = Duration.ofHours(1);

    private static final String[] REQUIRED = {"issuer", "authorization_endpoint", "token_endpoint", "jwks_uri"};

    private final OidcProperties props;
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();
    /** Solo se guardan documentos válidos: un fallo no se cachea y el siguiente ingreso vuelve a preguntar. */
    private final Cache<String, JsonNode> cache = Caffeine.newBuilder().expireAfterWrite(CACHE_TTL).maximumSize(8).build();

    public OidcDiscovery(OidcProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().connectTimeout(props.timeout()).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** URL del documento de descubrimiento de {@code google} o {@code microsoft}. */
    public String discoveryUrl(String provider) {
        return switch (provider) {
            case "google" -> trimSlash(props.googleIssuer()) + "/.well-known/openid-configuration";
            case "microsoft" -> trimSlash(props.microsoftAuthority()) + "/common/v2.0/.well-known/openid-configuration";
            default -> throw new IllegalArgumentException("unknown provider");
        };
    }

    /** El documento validado, de la caché de una hora o, si no está, descargado con {@link #fetch}. */
    public JsonNode metadata(String provider) {
        return cache.get(provider, this::fetch);
    }

    /** GET del documento con el tope de {@code app.sso.timeout}; devuelve el JSON con los campos obligatorios o lanza. */
    public JsonNode fetch(String provider) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(discoveryUrl(provider))).timeout(props.timeout())
                .header("Accept", "application/json").GET().build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DiscoveryException("discovery interrupted", e);
        } catch (IOException e) {
            throw new DiscoveryException("discovery unreachable: " + e.getClass().getSimpleName(), e);
        }
        if (res.statusCode() != 200) throw new DiscoveryException("discovery status " + res.statusCode());
        JsonNode doc;
        try {
            doc = json.readTree(res.body());
        } catch (RuntimeException e) {
            throw new DiscoveryException("discovery is not valid JSON", e);
        }
        if (doc == null || !doc.isObject()) throw new DiscoveryException("discovery is not a JSON object");
        for (String field : REQUIRED) {
            if (!doc.path(field).isString() || doc.path(field).asString().isBlank()) throw new DiscoveryException("discovery lacks " + field);
        }
        return doc;
    }

    private static String trimSlash(String s) { return s.endsWith("/") ? s.substring(0, s.length() - 1) : s; }
}
