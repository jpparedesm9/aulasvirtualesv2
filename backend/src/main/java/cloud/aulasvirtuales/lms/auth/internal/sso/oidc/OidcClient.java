package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Resource;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Cliente OIDC de Google y Microsoft (spec §5): arma la URL de autorización (code + PKCE S256, state, nonce,
 * {@code prompt=select_account}), canjea el {@code code} en el endpoint de tokens y valida el ID token (firma RS256 con el JWKS
 * del proveedor, {@code iss}, {@code aud}, {@code exp}/{@code iat} con tolerancia corta y {@code nonce}). Descubrimiento y JWKS
 * en caché una hora (y, si el proveedor no responde al renovarlos, los últimos buenos hasta 24 h); cada llamada (cabeceras y
 * cuerpo) en el plazo total de {@code app.sso.timeout} y sin seguir redirecciones ({@link OidcHttp}). Nunca registra tokens,
 * {@code code}, secretos ni correos.
 */
@Component
public class OidcClient {

    private static final Logger log = LoggerFactory.getLogger(OidcClient.class);

    /** Tolerancia de reloj para {@code exp}, {@code nbf} e {@code iat}. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(60);
    /** Vida de las claves publicadas en caché (Global Constraints). Una clave desconocida fuerza una recarga (con límite de frecuencia). */
    static final Duration JWKS_TTL = Duration.ofHours(1);
    /**
     * Si el proveedor no responde al renovar las claves, las últimas descargadas se siguen usando hasta esta edad (igual que el
     * descubrimiento): una caída del proveedor justo al vencer la hora no debe tumbar todos los ingresos.
     */
    static final Duration JWKS_MAX_AGE_ON_FAILURE = Duration.ofHours(24);
    /** Mínimo entre dos descargas forzadas del JWKS por una clave desconocida (el valor por defecto de Nimbus). */
    private static final Duration JWKS_RATE_LIMIT = Duration.ofSeconds(30);
    /** Único algoritmo aceptado: Google y Microsoft firman los ID tokens con RS256. Nunca {@code none} ni HMAC. */
    private static final JWSAlgorithm ALGORITHM = JWSAlgorithm.RS256;
    private static final String SCOPE = "openid email profile";
    private static final Set<String> REQUIRED_CLAIMS = Set.of("iss", "sub", "aud", "exp", "iat", "nonce");
    private static final Pattern TENANT_ID = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    /** Google documenta que {@code iss} puede llegar también sin esquema. */
    private static final String GOOGLE_ISSUER = "https://accounts.google.com";
    private static final String GOOGLE_ISSUER_NO_SCHEME = "accounts.google.com";

    private final OidcProperties props;
    private final OidcDiscovery discovery;
    private final SsoProviders providers;
    private final OidcHttp http;
    private final Duration jwksTtl;
    private final JsonMapper json = JsonMapper.builder().build();
    private final ConcurrentMap<String, JWKSource<SecurityContext>> keySources = new ConcurrentHashMap<>();

    @Autowired
    public OidcClient(OidcProperties props, OidcDiscovery discovery, SsoProviders providers) {
        this(props, discovery, providers, JWKS_TTL);
    }

    /** {@code jwksTtl}: vida de las claves en caché; solo los tests la acortan. */
    OidcClient(OidcProperties props, OidcDiscovery discovery, SsoProviders providers, Duration jwksTtl) {
        this.props = props;
        this.discovery = discovery;
        this.providers = providers;
        this.http = new OidcHttp(props.timeout());
        this.jwksTtl = jwksTtl;
    }

    /**
     * URL del proveedor a la que se redirige el navegador. Lanza {@code SsoFailure("not_enabled")} si el proveedor no existe o la
     * plataforma no tiene sus credenciales, y {@code SsoFailure("failed")} si el descubrimiento falla.
     */
    public URI authorizationUrl(String provider, String state, String nonce, String codeChallenge) {
        if (!isKnown(provider)) throw new SsoFailure("not_enabled", "unknown provider");
        SsoProviders.Credentials creds = providers.credentials(provider)
                .orElseThrow(() -> new SsoFailure("not_enabled", provider + " credentials missing"));
        String endpoint;
        try {
            endpoint = discovery.metadata(provider).path("authorization_endpoint").asString();
        } catch (OidcDiscovery.DiscoveryException e) {
            log.warn("sso {} discovery failed: {}", provider, e.getMessage());
            throw SsoFailure.failed(provider + " discovery failed");
        }
        Map<String, String> q = new LinkedHashMap<>();
        q.put("client_id", creds.clientId());
        q.put("response_type", "code");
        q.put("response_mode", "query");
        q.put("scope", SCOPE);
        q.put("redirect_uri", props.redirectUri(provider));
        q.put("state", state);
        q.put("nonce", nonce);
        q.put("code_challenge", codeChallenge);
        q.put("code_challenge_method", "S256");
        q.put("prompt", "select_account");
        return URI.create(endpoint + (endpoint.contains("?") ? "&" : "?") + encode(q));
    }

    /**
     * Canjea {@code code} (con el verificador PKCE y el secreto de la aplicación), valida el ID token y aplica las reglas de
     * identidad y correo ({@link IdentityRules}). Cualquier fallo de red, de token o de validación: {@code SsoFailure("failed")}.
     */
    public VerifiedIdentity exchange(String provider, String code, String codeVerifier, String expectedNonce) {
        try {
            return doExchange(provider, code, codeVerifier, expectedNonce);
        } catch (SsoFailure e) {
            log.warn("sso {} sign-in rejected: {}", provider, e.getMessage());
            throw e.code().equals("failed") ? e : SsoFailure.failed(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("sso {} sign-in rejected: {}", provider, e.getClass().getSimpleName());
            throw SsoFailure.failed("unexpected " + e.getClass().getSimpleName());
        }
    }

    private VerifiedIdentity doExchange(String provider, String code, String codeVerifier, String expectedNonce) {
        if (!isKnown(provider)) throw SsoFailure.failed("unknown provider");
        if (isBlank(code) || isBlank(codeVerifier) || isBlank(expectedNonce)) throw SsoFailure.failed("missing code, verifier or nonce");
        SsoProviders.Credentials creds = providers.credentials(provider).orElseThrow(() -> SsoFailure.failed("credentials missing"));
        JsonNode meta;
        try {
            meta = discovery.metadata(provider);
        } catch (OidcDiscovery.DiscoveryException e) {
            throw SsoFailure.failed("discovery failed: " + e.getMessage());
        }
        String idToken = redeem(provider, meta.path("token_endpoint").asString(), creds, code, codeVerifier);
        JWTClaimsSet claims = validate(provider, meta, idToken, creds.clientId(), expectedNonce);
        return IdentityRules.identityFor(provider, claims);
    }

    /** POST al endpoint de tokens; devuelve el {@code id_token}. */
    private String redeem(String provider, String tokenEndpoint, SsoProviders.Credentials creds, String code, String codeVerifier) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", props.redirectUri(provider));
        form.put("client_id", creds.clientId());
        form.put("client_secret", creds.clientSecret());
        form.put("code_verifier", codeVerifier);
        HttpRequest req = HttpRequest.newBuilder(URI.create(tokenEndpoint)).timeout(props.timeout())
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form))).build();
        OidcHttp.Response res;
        try {
            res = http.send(req);
        } catch (IOException e) {
            throw SsoFailure.failed("token endpoint unreachable: " + e.getClass().getSimpleName());
        }
        JsonNode body = parse(res.body());
        if (res.status() != 200) {
            throw SsoFailure.failed("token endpoint status " + res.status() + " error=" + safeErrorCode(body));
        }
        String idToken = body == null ? null : body.path("id_token").asString(null);
        if (isBlank(idToken)) throw SsoFailure.failed("token response without id_token");
        return idToken;
    }

    /** Firma, emisor, audiencia, fechas y nonce. Devuelve los claims solo si todo cuadra. */
    private JWTClaimsSet validate(String provider, JsonNode meta, String idToken, String clientId, String expectedNonce) {
        SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(idToken);   // un token sin firmar (alg none) no es un JWS: falla aquí
        } catch (ParseException e) {
            throw SsoFailure.failed("id token is not a signed JWT");
        }
        if (!ALGORITHM.equals(jwt.getHeader().getAlgorithm())) throw SsoFailure.failed("id token alg " + jwt.getHeader().getAlgorithm());

        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(ALGORITHM, keySource(meta.path("jwks_uri").asString())));
        DefaultJWTClaimsVerifier<SecurityContext> verifier = new DefaultJWTClaimsVerifier<>(clientId, null, REQUIRED_CLAIMS);
        verifier.setMaxClockSkew((int) CLOCK_SKEW.toSeconds());
        processor.setJWTClaimsSetVerifier(verifier);
        JWTClaimsSet claims;
        try {
            claims = processor.process(jwt, null);
        } catch (BadJOSEException | JOSEException e) {
            throw SsoFailure.failed("id token rejected: " + e.getMessage());
        }

        if (!List.of(clientId).equals(claims.getAudience())) throw SsoFailure.failed("id token audience is not exactly the client id");
        Date iat = claims.getIssueTime();
        if (iat.toInstant().isAfter(Instant.now().plus(CLOCK_SKEW))) throw SsoFailure.failed("id token issued in the future");
        if (!(claims.getClaim("nonce") instanceof String nonce) || !constantTimeEquals(nonce, expectedNonce)) {
            throw SsoFailure.failed("id token nonce mismatch");
        }
        if (!expectedIssuers(provider, meta, claims).contains(claims.getIssuer())) throw SsoFailure.failed("id token issuer mismatch");
        return claims;
    }

    /**
     * Google: el emisor del descubrimiento, que debe ser el configurado. Microsoft: {@code <authority>/<tid>/v2.0} con el {@code tid}
     * del propio token (la metadata de {@code common} trae {@code {tenantid}}), así un token de otro tenant no pasa por éste.
     */
    private Set<String> expectedIssuers(String provider, JsonNode meta, JWTClaimsSet claims) {
        if ("google".equals(provider)) {
            String configured = trimSlash(props.googleIssuer());
            if (!configured.equals(meta.path("issuer").asString())) throw SsoFailure.failed("google discovery issuer differs from configured");
            return GOOGLE_ISSUER.equals(configured) ? Set.of(GOOGLE_ISSUER, GOOGLE_ISSUER_NO_SCHEME) : Set.of(configured);
        }
        if (!(claims.getClaim("tid") instanceof String tid) || !TENANT_ID.matcher(tid).matches()) {
            throw SsoFailure.failed("microsoft id token without a valid tid");
        }
        return Set.of(trimSlash(props.microsoftAuthority()) + "/" + tid + "/v2.0");
    }

    /**
     * Fuente de claves de Nimbus por {@code jwks_uri}. {@code computeIfAbsent} solo construye la fuente (sin red). La descarga va
     * fuera de todo {@code synchronized}: la caché de Nimbus 10.9.1 ({@code CachingJWKSetSource}) usa un {@code ReentrantLock}, que
     * no fija el hilo portador de un hilo virtual, y los que esperan se rinden en {@code app.sso.timeout}; el monitor de
     * {@code RateLimitedJWKSetSource} solo cuenta peticiones y lo suelta antes de descargar. Con {@code outageTolerant}, si la
     * renovación falla se siguen usando las últimas claves buenas ({@link #JWKS_MAX_AGE_ON_FAILURE}).
     */
    private JWKSource<SecurityContext> keySource(String jwksUri) {
        return keySources.computeIfAbsent(jwksUri, uri -> JWKSourceBuilder.<SecurityContext>create(toUrl(uri), this::retrieveKeys)
                .cache(jwksTtl.toMillis(), props.timeout().toMillis())
                .refreshAheadCache(false)
                .rateLimited(Math.min(JWKS_RATE_LIMIT.toMillis(), jwksTtl.toMillis() / 2))
                .outageTolerant(JWKS_MAX_AGE_ON_FAILURE.toMillis())
                .build());
    }

    /** Descarga del JWKS con el mismo cliente HTTP (tope de tiempo, sin redirecciones, tamaño acotado). */
    private Resource retrieveKeys(URL url) throws IOException {
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(url.toURI()).timeout(props.timeout()).header("Accept", "application/json").GET().build();
        } catch (java.net.URISyntaxException e) {
            throw new IOException("bad jwks uri", e);
        }
        OidcHttp.Response res = http.send(req);
        if (res.status() != 200) throw new IOException("jwks status " + res.status());
        return new Resource(res.body(), "application/json");
    }

    private JsonNode parse(String body) {
        try {
            JsonNode node = json.readTree(body);
            return node != null && node.isObject() ? node : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Solo el código OAuth ({@code invalid_grant}…), nunca la descripción: es lo único que va al registro. */
    private static String safeErrorCode(JsonNode body) {
        String error = body == null ? null : body.path("error").asString(null);
        if (error == null || !error.matches("[a-z_]{1,40}")) return "-";
        return error;
    }

    private static String encode(Map<String, String> params) {
        return params.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8).replace("+", "%20") + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("&"));
    }

    private static URL toUrl(String uri) {
        try {
            return URI.create(uri).toURL();
        } catch (MalformedURLException | IllegalArgumentException e) {
            throw SsoFailure.failed("bad jwks_uri in discovery");
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isKnown(String provider) { return "google".equals(provider) || "microsoft".equals(provider); }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    private static String trimSlash(String s) { return s.replaceAll("/+$", ""); }
}
