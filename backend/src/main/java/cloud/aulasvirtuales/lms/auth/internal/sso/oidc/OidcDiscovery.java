package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Descarga el documento de descubrimiento OIDC de un proveedor (sin caché: quien lo necesite en caliente lo cachea). */
@Component
public class OidcDiscovery {

    /** El proveedor no respondió, respondió mal o el documento está incompleto. Su mensaje nunca lleva secretos. */
    public static class DiscoveryException extends RuntimeException {
        public DiscoveryException(String message) { super(message); }

        public DiscoveryException(String message, Throwable cause) { super(message, cause); }
    }

    private static final String[] REQUIRED = {"issuer", "authorization_endpoint", "token_endpoint", "jwks_uri"};

    private final OidcProperties props;
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();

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
