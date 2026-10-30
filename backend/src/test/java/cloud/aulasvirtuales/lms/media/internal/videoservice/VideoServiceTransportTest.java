package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kiwikoders.video.VideoServiceException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
}
