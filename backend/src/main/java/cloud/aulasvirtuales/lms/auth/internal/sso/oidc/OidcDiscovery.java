package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Documento de descubrimiento OIDC de un proveedor. {@link #metadata} lo guarda una hora (lo usa el ingreso);
 * {@link #fetch} siempre pregunta al proveedor (lo usa el botón «Probar» de los ajustes).
 *
 * <p>Un proveedor lento o caído no debe tocar al resto del backend (spec §3: la contraseña sigue ahí). Por eso la descarga nunca
 * ocurre dentro de un {@code synchronized} ni del {@code compute} de un mapa o una caché: con hilos virtuales en JDK 21 eso fija el
 * hilo portador, y unos cuantos ingresos a la vez dejaban sin portadores a todas las peticiones. En su lugar, una sola descarga
 * por proveedor a la vez (el primero descarga; los demás esperan su resultado con un {@link CompletableFuture}, que no fija, y se
 * rinden en {@code app.sso.timeout}); y si la descarga falla se sigue sirviendo el último documento bueno.
 */
@Component
public class OidcDiscovery {

    private static final Logger log = LoggerFactory.getLogger(OidcDiscovery.class);

    /** El proveedor no respondió, respondió mal o el documento está incompleto. Su mensaje nunca lleva secretos. */
    public static class DiscoveryException extends RuntimeException {
        public DiscoveryException(String message) { super(message); }

        public DiscoveryException(String message, Throwable cause) { super(message, cause); }
    }

    /** Vida del documento en caché (Global Constraints: descubrimiento y JWKS en caché 1 h). */
    static final Duration CACHE_TTL = Duration.ofHours(1);
    /** Si una renovación falla, el último documento bueno se sigue sirviendo hasta esta edad (los documentos casi nunca cambian). */
    static final Duration MAX_AGE_ON_FAILURE = Duration.ofHours(24);
    /** Tras una renovación fallida que sirvió el documento anterior, cuánto se espera antes de volver a preguntar. */
    static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(1);

    private static final String[] REQUIRED = {"issuer", "authorization_endpoint", "token_endpoint", "jwks_uri"};

    /** Documento bueno, cuándo se descargó y desde cuándo hay que volver a preguntar. */
    private record Entry(JsonNode doc, Instant fetchedAt, Instant refreshAt) { }

    private final OidcProperties props;
    private final OidcHttp http;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();
    /** Solo documentos válidos, uno por proveedor conocido: un fallo sin documento anterior no se guarda y el siguiente ingreso vuelve a preguntar. */
    private final ConcurrentMap<String, Entry> docs = new ConcurrentHashMap<>();
    /** La descarga en curso de cada proveedor; los que llegan mientras tanto esperan este mismo resultado. */
    private final ConcurrentMap<String, CompletableFuture<JsonNode>> inFlight = new ConcurrentHashMap<>();

    @Autowired
    public OidcDiscovery(OidcProperties props) { this(props, Clock.systemUTC()); }

    OidcDiscovery(OidcProperties props, Clock clock) {
        this.props = props;
        this.http = new OidcHttp(props.timeout());
        this.clock = clock;
    }

    /** URL del documento de descubrimiento de {@code google} o {@code microsoft}. */
    public String discoveryUrl(String provider) {
        return switch (provider) {
            case "google" -> trimSlash(props.googleIssuer()) + "/.well-known/openid-configuration";
            case "microsoft" -> trimSlash(props.microsoftAuthority()) + "/common/v2.0/.well-known/openid-configuration";
            default -> throw new IllegalArgumentException("unknown provider");
        };
    }

    /**
     * El documento validado: de la caché de una hora o, si venció, descargado con {@link #fetch} (una sola descarga por
     * proveedor a la vez). Si la descarga falla o no llega a tiempo, el último documento bueno mientras no pase de
     * {@link #MAX_AGE_ON_FAILURE}; si no hay ninguno, {@link DiscoveryException}. Nadie espera más de {@code app.sso.timeout}.
     */
    public JsonNode metadata(String provider) {
        discoveryUrl(provider);   // proveedor desconocido: fuera antes de tocar los mapas
        Entry entry = docs.get(provider);
        if (entry != null && clock.instant().isBefore(entry.refreshAt())) return entry.doc();
        CompletableFuture<JsonNode> mine = new CompletableFuture<>();
        CompletableFuture<JsonNode> running = inFlight.putIfAbsent(provider, mine);
        if (running != null) {
            JsonNode stale = lastGood(entry);   // otro ya está renovando: el documento anterior sirve mientras tanto
            return stale != null ? stale : await(provider, running);
        }
        try {
            JsonNode doc = refresh(provider);
            mine.complete(doc);
            return doc;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(provider, mine);
        }
    }

    /** Lo hace quien ganó la descarga: vuelve a mirar (otro pudo terminar justo antes), descarga y, si falla, cae al documento anterior. */
    private JsonNode refresh(String provider) {
        Entry entry = docs.get(provider);
        if (entry != null && clock.instant().isBefore(entry.refreshAt())) return entry.doc();
        try {
            JsonNode doc = fetch(provider);
            Instant now = clock.instant();
            docs.put(provider, new Entry(doc, now, now.plus(CACHE_TTL)));
            return doc;
        } catch (DiscoveryException e) {
            JsonNode stale = lastGood(entry);
            if (stale == null) throw e;
            log.warn("sso {} discovery refresh failed, serving the last good document: {}", provider, e.getMessage());
            docs.put(provider, new Entry(stale, entry.fetchedAt(), clock.instant().plus(RETRY_AFTER_FAILURE)));
            return stale;
        }
    }

    /** Espera la descarga de otro, como mucho {@code app.sso.timeout}; si no llega, el documento anterior o fallo. */
    private JsonNode await(String provider, CompletableFuture<JsonNode> running) {
        try {
            return running.get(props.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            // quien descargó ya cayó al documento anterior si lo había: su fallo significa que no hay ninguno utilizable
            throw new DiscoveryException(e.getCause() == null ? "discovery failed" : e.getCause().getMessage(), e.getCause());
        } catch (TimeoutException e) {
            JsonNode stale = lastGood(docs.get(provider));
            if (stale != null) return stale;
            throw new DiscoveryException("discovery still loading after " + props.timeout().toMillis() + " ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DiscoveryException("interrupted while waiting for discovery", e);
        }
    }

    private JsonNode lastGood(Entry entry) {
        return entry != null && clock.instant().isBefore(entry.fetchedAt().plus(MAX_AGE_ON_FAILURE)) ? entry.doc() : null;
    }

    /** GET del documento en el plazo total de {@code app.sso.timeout} (cabeceras y cuerpo acotado); devuelve el JSON con los campos obligatorios o lanza. */
    public JsonNode fetch(String provider) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(discoveryUrl(provider))).timeout(props.timeout())
                .header("Accept", "application/json").GET().build();
        OidcHttp.Response res;
        try {
            res = http.send(req);
        } catch (IOException e) {
            throw new DiscoveryException("discovery unreachable: " + e.getClass().getSimpleName(), e);
        }
        if (res.status() != 200) throw new DiscoveryException("discovery status " + res.status());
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
