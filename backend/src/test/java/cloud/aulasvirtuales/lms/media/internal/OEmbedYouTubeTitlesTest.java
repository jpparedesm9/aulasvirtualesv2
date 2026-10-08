package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OEmbedYouTubeTitlesTest {

    static final YouTubeLink LINK = new YouTubeLink("dQw4w9WgXcQ");
    HttpServer server;
    String base;
    final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", ex -> { hits.incrementAndGet(); reply(ex, 200, "{\"title\":\"  Clase 1: célula  \",\"author_name\":\"x\"}"); });
        server.createContext("/redirect", ex -> { ex.getResponseHeaders().add("Location", base + "/ok"); reply(ex, 302, ""); });
        server.createContext("/missing", ex -> reply(ex, 404, "{}"));
        server.createContext("/big", ex -> reply(ex, 200, "{\"title\":\"" + "x".repeat(70_000) + "\"}"));
        server.createContext("/slow", ex -> {
            try { Thread.sleep(1_500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            reply(ex, 200, "{\"title\":\"Tarde\"}");
        });
        server.createContext("/drip", ex -> {
            byte[] head = "{\"title\":\"".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, head.length + 100);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(head);
                out.flush();
                Thread.sleep(3_000);
            } catch (IOException | InterruptedException ignored) { /* el cliente cortó */ }
            ex.close();
        });
        server.createContext("/ctrl", ex -> reply(ex, 200, "{\"title\":\"a\\nb\"}"));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() { server.stop(0); }

    static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            try (OutputStream out = ex.getResponseBody()) { out.write(b); }
        }
        ex.close();
    }

    OEmbedYouTubeTitles client(String path, boolean enabled, Duration timeout) {
        return new OEmbedYouTubeTitles(new YouTubeProperties(enabled, base + path, timeout), JsonMapper.builder().build());
    }

    @Test
    void readsAndTrimsTheTitle() {
        assertThat(client("/ok", true, Duration.ofSeconds(3)).title(LINK)).contains("Clase 1: célula");
    }

    @Test
    void neverFollowsRedirectsNorAcceptsErrorsOrHugeBodies() {
        assertThat(client("/redirect", true, Duration.ofSeconds(3)).title(LINK)).isEmpty();
        assertThat(hits.get()).isZero();
        assertThat(client("/missing", true, Duration.ofSeconds(3)).title(LINK)).isEmpty();
        assertThat(client("/big", true, Duration.ofSeconds(3)).title(LINK)).isEmpty();
    }

    @Test
    void givesUpAfterTheTimeout() {
        assertThat(client("/slow", true, Duration.ofMillis(300)).title(LINK)).isEmpty();
    }

    @Test
    void givesUpWhenTheBodyDripsAfterImmediateHeaders() {
        long start = System.nanoTime();
        assertThat(client("/drip", true, Duration.ofMillis(500)).title(LINK)).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2_000));
    }

    @Test
    void stripsControlCharactersFromTheTitle() {
        assertThat(client("/ctrl", true, Duration.ofSeconds(3)).title(LINK)).contains("a b");
    }

    @Test
    void disabledMakesNoRequest() {
        assertThat(client("/ok", false, Duration.ofSeconds(3)).title(LINK)).isEmpty();
        assertThat(hits.get()).isZero();
    }
}
