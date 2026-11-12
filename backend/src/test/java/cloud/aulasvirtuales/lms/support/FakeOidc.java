package cloud.aulasvirtuales.lms.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Google y Microsoft simulados en un HttpServer local (uno por JVM): documentos de descubrimiento OIDC, endpoint de tokens y
 * claves publicadas (JWKS) con una clave RSA que solo conoce el test. AbstractIntegrationTest apunta {@code app.sso.google-issuer}
 * y {@code app.sso.microsoft-authority} aquí: ningún test llama a Google ni a Microsoft.
 * El estado es global a la JVM: los consumidores deben llamar a {@link #reset()}. Las respuestas de tokens van por {@code code}
 * (cada test usa los suyos), así que dos tests no se pisan.
 */
public final class FakeOidc {
    private static final FakeOidc INSTANCE = new FakeOidc();

    public static final String GOOGLE_TOKEN_PATH = "/token";
    public static final String GOOGLE_JWKS_PATH = "/oauth2/v3/certs";
    public static final String GOOGLE_DISCOVERY_PATH = "/.well-known/openid-configuration";
    public static final String MICROSOFT_TOKEN_PATH = "/common/oauth2/v2.0/token";
    public static final String MICROSOFT_JWKS_PATH = "/common/discovery/v2.0/keys";
    public static final String MICROSOFT_DISCOVERY_PATH = "/common/v2.0/.well-known/openid-configuration";

    /** delay: antes de las cabeceras. bodyStall: tras las cabeceras y el primer byte del cuerpo. */
    private record TokenReply(String idToken, Duration delay, Duration bodyStall) { }

    private final HttpServer server;
    private final RSAKey initialKey;
    private final AtomicInteger keyCounter = new AtomicInteger(1);
    private volatile RSAKey signingKey;
    private volatile int failStatus;
    private final Map<String, Duration> stalledPaths = new ConcurrentHashMap<>();
    private final Map<String, TokenReply> replies = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> tokenRequests = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();

    private FakeOidc() {
        try {
            initialKey = new RSAKeyGenerator(2048).keyID("fake-oidc-1").generate();
            signingKey = initialKey;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException | JOSEException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeOidc get() { return INSTANCE; }

    /** Sirve como emisor de Google ({@code /.well-known/…}) y como autoridad de Microsoft ({@code /common/v2.0/.well-known/…}). */
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public void reset() {
        failStatus = 0;
        stalledPaths.clear();
        signingKey = initialKey;
        replies.clear();
        tokenRequests.clear();
        hits.clear();
    }

    /** Responde {@code status} a toda petición (descubrimiento, tokens y claves). */
    public void failWith(int status) { failStatus = status; }

    /** Las respuestas a {@code path} mandan cabeceras y un byte del cuerpo y se quedan calladas {@code stall} (cuerpo colgado). */
    public void stallBody(String path, Duration stall) { stalledPaths.put(path, stall); }

    /** Rota la clave: firma y publica una nueva con otro {@code kid}; la anterior deja de estar en el JWKS. {@link #reset()} vuelve a la inicial. */
    public RSAKey rotateKey() {
        try {
            signingKey = new RSAKeyGenerator(2048).keyID("fake-oidc-" + keyCounter.incrementAndGet()).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return signingKey;
    }

    /** La clave con la que firma {@link #sign}; su parte pública es la que publica el JWKS. */
    public RSAKey signingKey() { return signingKey; }

    /** ID token RS256 firmado con la clave publicada. */
    public String sign(JWTClaimsSet claims) { return signWith(signingKey, claims); }

    /** ID token RS256 firmado con otra clave (mismo {@code kid} si se quiere probar una firma falsa). */
    public static String signWith(RSAKey key, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** El endpoint de tokens canjea {@code code} por {@code idToken}; cualquier otro code recibe {@code invalid_grant}. */
    public void tokenFor(String code, String idToken) { tokenFor(code, idToken, Duration.ZERO); }

    /** Igual, pero tarda {@code delay} en responder (para probar el tiempo máximo). */
    public void tokenFor(String code, String idToken, Duration delay) { replies.put(code, new TokenReply(idToken, delay, Duration.ZERO)); }

    /** Igual, pero manda cabeceras y un byte y deja el cuerpo colgado {@code stall}. */
    public void tokenWithStalledBody(String code, String idToken, Duration stall) {
        replies.put(code, new TokenReply(idToken, Duration.ZERO, stall));
    }

    /** Los parámetros del formulario con que se canjeó {@code code}, o {@code null} si nadie lo canjeó. */
    public Map<String, String> tokenRequest(String code) { return tokenRequests.get(code); }

    /** Cuántas peticiones llegaron a {@code path} desde el último {@link #reset()}. */
    public int hits(String path) {
        AtomicInteger n = hits.get(path);
        return n == null ? 0 : n.get();
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        hits.computeIfAbsent(path, p -> new AtomicInteger()).incrementAndGet();
        int status = 200;
        String body;
        Duration stall = stalledPaths.getOrDefault(path, Duration.ZERO);
        if (failStatus != 0) {
            status = failStatus;
            body = "{\"error\":\"down\"}";
        } else if (path.equals(GOOGLE_DISCOVERY_PATH)) {
            body = document(baseUrl(), "/o/oauth2/v2/auth", GOOGLE_TOKEN_PATH, GOOGLE_JWKS_PATH);
        } else if (path.equals(MICROSOFT_DISCOVERY_PATH)) {
            body = document(baseUrl() + "/{tenantid}/v2.0", "/common/oauth2/v2.0/authorize", MICROSOFT_TOKEN_PATH, MICROSOFT_JWKS_PATH);
        } else if (path.equals(GOOGLE_JWKS_PATH) || path.equals(MICROSOFT_JWKS_PATH)) {
            body = new JWKSet(signingKey.toPublicJWK()).toString();
        } else if ((path.equals(GOOGLE_TOKEN_PATH) || path.equals(MICROSOFT_TOKEN_PATH)) && "POST".equals(ex.getRequestMethod())) {
            Map<String, String> form = form(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String code = form.getOrDefault("code", "");
            tokenRequests.put(code, form);
            TokenReply reply = replies.get(code);
            if (reply == null) {
                status = 400;
                body = "{\"error\":\"invalid_grant\"}";
            } else {
                if (!reply.delay().isZero()) sleep(reply.delay());
                if (!reply.bodyStall().isZero()) stall = reply.bodyStall();
                body = "{\"access_token\":\"fake-access\",\"token_type\":\"Bearer\",\"expires_in\":3600,\"id_token\":\"%s\"}".formatted(reply.idToken());
            }
        } else {
            status = 404;
            body = "{}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            if (stall.isZero()) {
                out.write(bytes);
            } else {
                out.write(bytes, 0, 1);
                out.flush();
                sleep(stall);
                out.write(bytes, 1, bytes.length - 1);
            }
        } catch (IOException e) {
            // el cliente ya colgó (plazo vencido): nada que hacer
        }
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Map<String, String> form(String body) {
        Map<String, String> out = new HashMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq), v = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private String document(String issuer, String auth, String token, String jwks) {
        return "{\"issuer\":\"%s\",\"authorization_endpoint\":\"%s%s\",\"token_endpoint\":\"%s%s\",\"jwks_uri\":\"%s%s\"}"
                .formatted(issuer, baseUrl(), auth, baseUrl(), token, baseUrl(), jwks);
    }
}
