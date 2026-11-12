package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * Documentos de descubrimiento OIDC de Google y Microsoft simulados en un HttpServer local (uno por JVM). AbstractIntegrationTest
 * apunta {@code app.sso.google-issuer} y {@code app.sso.microsoft-authority} aquí: ningún test llama a Google ni a Microsoft.
 * El estado es global a la JVM: los consumidores deben llamar a {@link #reset()}.
 */
public final class FakeOidc {
    private static final FakeOidc INSTANCE = new FakeOidc();

    private final HttpServer server;
    private volatile int failStatus;

    private FakeOidc() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeOidc get() { return INSTANCE; }

    /** Sirve como emisor de Google ({@code /.well-known/…}) y como autoridad de Microsoft ({@code /common/v2.0/.well-known/…}). */
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public void reset() { failStatus = 0; }

    /** Responde {@code status} a toda petición de descubrimiento. */
    public void failWith(int status) { failStatus = status; }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        int status = 200;
        String body;
        if (failStatus != 0) {
            status = failStatus;
            body = "{\"error\":\"down\"}";
        } else if (path.equals("/.well-known/openid-configuration")) {
            body = document(baseUrl(), "/o/oauth2/v2/auth", "/token", "/oauth2/v3/certs");
        } else if (path.equals("/common/v2.0/.well-known/openid-configuration")) {
            body = document(baseUrl() + "/{tenantid}/v2.0", "/common/oauth2/v2.0/authorize", "/common/oauth2/v2.0/token", "/common/discovery/v2.0/keys");
        } else {
            status = 404;
            body = "{}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) { out.write(bytes); }
    }

    private String document(String issuer, String auth, String token, String jwks) {
        return "{\"issuer\":\"%s\",\"authorization_endpoint\":\"%s%s\",\"token_endpoint\":\"%s%s\",\"jwks_uri\":\"%s%s\"}"
                .formatted(issuer, baseUrl(), auth, baseUrl(), token, baseUrl(), jwks);
    }
}
