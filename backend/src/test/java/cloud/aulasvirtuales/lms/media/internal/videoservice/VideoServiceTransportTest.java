package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kiwikoders.video.VideoServiceException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VideoServiceTransportTest {

    static final String API_KEY = "vp_test_key_not_real_AAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    HttpServer server;
    String base;
    final AtomicReference<String> auth = new AtomicReference<>();
    final AtomicReference<String> lastMethodPath = new AtomicReference<>();
    final java.util.List<AutoCloseable> toClose = new java.util.ArrayList<>();

    final VideoServiceConfig config() { return new VideoServiceConfig(base, "https://video.example.test", "prj_X", API_KEY, "ps", "ws", "", "", ""); }

    void reply(HttpExchange ex, int status, String body) throws IOException {
        auth.set(ex.getRequestHeaders().getFirst("Authorization"));
        lastMethodPath.set(ex.getRequestMethod() + " " + ex.getRequestURI());
        ex.getRequestBody().readAllBytes();
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) ex.getResponseBody().write(b);
        ex.close();
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() throws Exception {
        server.stop(0);
        for (AutoCloseable c : toClose) c.close();
    }

    VideoServiceTransport transport(Duration downloadTimeout) {
        VideoServiceProperties props = new VideoServiceProperties("https://api.example.test", Duration.ofSeconds(2), Duration.ofSeconds(2),
                Duration.ofHours(2), new VideoServiceProperties.Knowledge(0, 0, 0, downloadTimeout), null, null);
        VideoServiceClients clients = new VideoServiceClients(props);
        VideoServiceTransport t = new VideoServiceTransport(props, clients);
        toClose.add(t::close);
        toClose.add(clients::close);
        return t;
    }

    @Test
    void headStatusReturnsTheRedirectStatusWithoutFollowingItNorSendingCredentials() {
        server.createContext("/assets/player.js", ex -> {
            auth.set(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            ex.getResponseHeaders().add("Location", "https://evil.example/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        assertThat(transport(Duration.ofSeconds(3)).headStatus(base + "/assets/player.js")).isEqualTo(302);
        assertThat(auth.get()).isEqualTo("null");
    }

    @Test
    void headStatusWithInvalidUrlGivesAFixedCodeAndMessage() {
        assertThatThrownBy(() -> transport(Duration.ofSeconds(1)).headStatus("http://bad host/ x?SECRETSIG"))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("ARTIFACT_URL_INVALID");
                    assertThat(e.getMessage()).doesNotContain("SECRETSIG").doesNotContain("bad host");
                });
    }

    @Test
    void headStatusNetworkFailureIsNetworkErrorWithoutLeakingTheCause() throws IOException {
        int closed;
        try (var s = new java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { closed = s.getLocalPort(); }   // puerto libre y cerrado
        assertThatThrownBy(() -> transport(Duration.ofSeconds(1)).headStatus("http://127.0.0.1:" + closed + "/assets/player.js"))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("NETWORK_ERROR");
                    assertThat(e.getMessage()).doesNotContain("127.0.0.1").doesNotContain("Exception");
                });
    }

    @Test
    void downloadArtifactSendsNoCredentialsAndReturnsTheBytes() {
        server.createContext("/artifacts/a/knowledge.json", ex -> reply(ex, 200, "{\"ok\":true}"));
        server.start();
        byte[] got = transport(Duration.ofSeconds(2)).downloadArtifact(config(), base + "/artifacts/a/knowledge.json?X-Amz-Signature=SECRETSIG", 1024);
        assertThat(new String(got, StandardCharsets.UTF_8)).isEqualTo("{\"ok\":true}");
        assertThat(auth.get()).isNull();
    }

    @Test
    void downloadArtifactCapsTheBytesReadEvenWithoutContentLength() {
        // respuesta «chunked» (sin Content-Length): el tope se aplica a lo leído
        server.createContext("/artifacts/a/chunks.jsonl", ex -> {
            ex.sendResponseHeaders(200, 0);
            try (var out = ex.getResponseBody()) {
                out.write(new byte[4096]);
            }
        });
        server.start();
        VideoServiceTransport t = transport(Duration.ofSeconds(2));
        assertThatThrownBy(() -> t.downloadArtifact(config(), base + "/artifacts/a/chunks.jsonl?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("ARTIFACT_TOO_LARGE");
                    assertThat(e.getMessage()).isEqualTo("artefacto del análisis demasiado grande").doesNotContain("SECRETSIG");
                });
        assertThat(t.downloadArtifact(config(), base + "/artifacts/a/chunks.jsonl", 4096)).hasSize(4096);
    }

    @Test
    void downloadArtifactNeverFollowsRedirectsNorLeaksTheUrl() {
        server.createContext("/artifacts/a/knowledge.md", ex -> {
            ex.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        assertThatThrownBy(() -> transport(Duration.ofSeconds(2)).downloadArtifact(config(), base + "/artifacts/a/knowledge.md?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isEqualTo(302);
                    assertThat(e.code()).isEqualTo("HTTP_302");
                    assertThat(e.getMessage()).doesNotContain("SECRETSIG").doesNotContain("127.0.0.1").doesNotContain("169.254");
                });
    }

    @Test
    void downloadArtifactEnforcesTheDeadline() {
        server.createContext("/artifacts/a/knowledge.json", ex -> {
            try { Thread.sleep(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            reply(ex, 200, "{}");
        });
        server.start();
        assertThatThrownBy(() -> transport(Duration.ofMillis(300)).downloadArtifact(config(), base + "/artifacts/a/knowledge.json?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("TIMEOUT");
                    assertThat(e.getMessage()).isEqualTo("tiempo de espera agotado descargando un artefacto del análisis");
                });
        assertThatThrownBy(() -> transport(Duration.ofSeconds(1)).downloadArtifact(config(), "ftp://x/y", 1000)).isInstanceOf(VideoServiceException.class);
    }

    static InetAddress[] at(String host, int... ip) throws java.net.UnknownHostException {
        byte[] b = new byte[ip.length];
        for (int i = 0; i < ip.length; i++) b[i] = (byte) ip[i];
        return new InetAddress[]{InetAddress.getByAddress(host, b)};
    }

    @Test
    void artifactPolicyAcceptsHttpsToAPublicHost() {
        URI u = ArtifactUrlPolicy.check(config(), "https://artifacts.example.test/vp/k.json?X-Amz-Signature=S", h -> at(h, 93, 184, 216, 34));
        assertThat(u.getHost()).isEqualTo("artifacts.example.test");
        // el origen de la entrega configurada también vale (aunque sea otro host que la API)
        VideoServiceConfig c = new VideoServiceConfig("https://api.example.test", base, "prj_X", API_KEY, "ps", "ws", "", "", "");
        assertThat(ArtifactUrlPolicy.check(c, base + "/artifacts/a/knowledge.json", h -> { throw new AssertionError("no debe resolver"); }))
                .isNotNull();
    }

    @Test
    void artifactPolicyRejectsPlainHttpLiteralIpsAndPrivateResolutionsWithoutCallingOut() {
        server.createContext("/", ex -> reply(ex, 200, "{}"));
        server.start();
        VideoServiceTransport c = transport(Duration.ofSeconds(2));
        AtomicReference<InetAddress[]> answer = new AtomicReference<>();
        c.resolver(h -> answer.get());
        List<String> rejected = List.of("http://artifacts.example.test/k.json", "https://93.184.216.34/k.json", "https://[2606:4700::1]/k.json",
                "https://127.0.0.1:" + server.getAddress().getPort() + "/k.json", "http://127.0.0.1:1/k.json");
        for (String url : rejected) {
            assertThatThrownBy(() -> c.downloadArtifact(config(), url + "?X-Amz-Signature=SECRETSIG", 1000))
                    .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                        assertThat(e.code()).isEqualTo("ARTIFACT_URL_REJECTED");
                        assertThat(e.getMessage()).doesNotContain("SECRETSIG").doesNotContain("example").doesNotContain("127.0.0.1");
                    });
        }
        List<InetAddress[]> privates = new java.util.ArrayList<>();
        try {
            privates.add(at("h", 127, 0, 0, 1));
            privates.add(at("h", 169, 254, 169, 254));
            privates.add(at("h", 10, 1, 2, 3));
            privates.add(at("h", 192, 168, 0, 1));
            privates.add(at("h", 100, 64, 0, 1));
            privates.add(at("h", 0, 0, 0, 0));
            privates.add(new InetAddress[]{InetAddress.getByName("fd00::1")});
            privates.add(new InetAddress[]{InetAddress.getByName("fe80::1")});
            privates.add(new InetAddress[]{InetAddress.getByAddress("h", new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 127, 0, 0, 1})});
            privates.add(new InetAddress[]{at("h", 93, 184, 216, 34)[0], at("h", 10, 0, 0, 1)[0]});   // una pública y una privada: no
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        for (InetAddress[] a : privates) {
            answer.set(a);
            assertThatThrownBy(() -> c.downloadArtifact(config(), "https://artifacts.example.test/k.json?X-Amz-Signature=SECRETSIG", 1000))
                    .isInstanceOfSatisfying(VideoServiceException.class, e -> assertThat(e.code()).isEqualTo("ARTIFACT_URL_REJECTED"));
        }
        assertThatThrownBy(() -> c.downloadArtifact(config(), "https://user:pw@artifacts.example.test/k.json", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> assertThat(e.code()).isEqualTo("ARTIFACT_URL_INVALID"));
        assertThat(auth.get()).isNull();   // el servidor local nunca recibió nada
        assertThat(lastMethodPath.get()).isNull();
    }

    @Test
    void unresolvableHostIsANetworkErrorNotARejection() {
        VideoServiceTransport c = transport(Duration.ofSeconds(2));
        c.resolver(h -> { throw new java.net.UnknownHostException(h); });
        assertThatThrownBy(() -> c.downloadArtifact(config(), "https://artifacts.example.test/k.json?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("NETWORK_ERROR");
                    assertThat(e.getMessage()).doesNotContain("SECRETSIG").doesNotContain("example");
                });
    }
}
