package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.support.FakeBunny;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class BunnyHttpClientTest {

    final FakeBunny bunny = FakeBunny.get();
    final BunnyConfig config = new BunnyConfig(FakeBunny.LIBRARY_ID, FakeBunny.API_KEY, "", "", "");
    HttpServer odd;
    String oddBase;

    static BunnyProperties props(String base, Duration timeout) {
        return new BunnyProperties(base, "https://video.bunnycdn.com/tusupload", "https://player.mediadelivery.net/embed",
                "https://api.example.test", Duration.ofSeconds(2), timeout, Duration.ofHours(24), Duration.ofMinutes(15), Duration.ofMinutes(3));
    }

    BunnyHttpClient client(String base, Duration timeout) { return new BunnyHttpClient(props(base, timeout), JsonMapper.builder().build()); }

    @BeforeEach
    void start() throws IOException {
        bunny.reset();
        odd = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        odd.createContext("/library/12345/collections", ex -> {
            ex.getResponseHeaders().add("Location", "https://evil.example/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        odd.start();
        oddBase = "http://127.0.0.1:" + odd.getAddress().getPort();
    }

    @AfterEach
    void stop() { odd.stop(0); }

    @Test
    void createsCollectionsAndVideosWithTheAccessKeyHeader() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        String collection = c.createCollection(config, "tenant-x");
        String guid = c.createVideo(config, "Clase 1", collection);
        assertThat(bunny.video(guid)).hasValueSatisfying(v -> {
            assertThat(v.title()).isEqualTo("Clase 1");
            assertThat(v.collectionId()).isEqualTo(collection);
        });
        assertThat(c.countCollections(config)).isEqualTo(1);
        assertThat(bunny.count("POST", "/videos")).isEqualTo(1);
    }

    @Test
    void readsTheVideoAndTreatsMissingOnesAsAbsent() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        String guid = c.createVideo(config, "Clase", "");
        bunny.setStatus(guid, 4, 125, 9_000L);
        assertThat(c.getVideo(config, guid)).hasValueSatisfying(v -> {
            assertThat(v.status()).isEqualTo(4);
            assertThat(v.length()).isEqualTo(125);
            assertThat(v.storageSize()).isEqualTo(9_000L);
            assertThat(v.thumbnailFileName()).isEqualTo("thumbnail.jpg");
        });
        assertThat(c.getVideo(config, "00000000-0000-4000-8000-000000000000")).isEmpty();
    }

    @Test
    void deletingTwiceIsFine() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        String guid = c.createVideo(config, "Clase", "");
        c.deleteVideo(config, guid);
        c.deleteVideo(config, guid);
        assertThat(bunny.video(guid)).isEmpty();
    }

    @Test
    void errorsCarryTheStatusButNeverTheKey() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        BunnyConfig wrong = new BunnyConfig(FakeBunny.LIBRARY_ID, "otra-clave-12345678", "", "", "");
        assertThatThrownBy(() -> c.countCollections(wrong)).isInstanceOfSatisfying(BunnyException.class, e -> {
            assertThat(e.status()).isEqualTo(401);
            assertThat(e.getMessage()).doesNotContain("otra-clave-12345678");
        });
        bunny.failWith("POST", "/videos", 500);
        assertThatThrownBy(() -> c.createVideo(config, "X", "")).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isEqualTo(500));
    }

    @Test
    void neverFollowsRedirects() {
        BunnyHttpClient c = client(oddBase, Duration.ofMillis(300));
        assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isEqualTo(302));
    }

    @Test
    void invalidIdentifiersNeverLeaveTheProcess() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        for (String bad : new String[] {"slow", "../collections", "00000000-0000-4000-8000-000000000000/../x", "", " "}) {
            assertThatThrownBy(() -> c.deleteVideo(config, bad)).isInstanceOf(BunnyException.class);
            assertThatThrownBy(() -> c.getVideo(config, bad)).isInstanceOf(BunnyException.class);
        }
        assertThatThrownBy(() -> c.getVideo(config, null)).isInstanceOf(BunnyException.class);
        for (String badLibrary : new String[] {"12345/../x", "abc", "", "1234567890123"}) {
            BunnyConfig evil = new BunnyConfig(badLibrary, FakeBunny.API_KEY, "", "", "");
            assertThatThrownBy(() -> c.countCollections(evil)).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isZero());
        }
        assertThat(bunny.count("GET", "")).isZero();
        assertThat(bunny.count("DELETE", "")).isZero();
    }

    @Test
    void rejectsOversizedResponses() throws IOException {
        HttpServer big = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        big.createContext("/", ex -> {
            byte[] body = new byte[300 * 1024];
            java.util.Arrays.fill(body, (byte) ' ');
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        big.start();
        try {
            BunnyHttpClient c = client("http://127.0.0.1:" + big.getAddress().getPort(), Duration.ofSeconds(3));
            assertThatThrownBy(() -> c.countCollections(config)).isInstanceOf(BunnyException.class).hasMessageContaining("demasiado grande");
        } finally {
            big.stop(0);
        }
    }

    @Test
    void configToStringNeverPrintsTheKeys() {
        BunnyConfig full = new BunnyConfig("12345", "api-secret-1234", "token-secret-1234", "readonly-secret-1234", "vz-test.b-cdn.net");
        assertThat(full.toString()).doesNotContain("api-secret-1234", "token-secret-1234", "readonly-secret-1234").contains("12345");
        assertThat(full.canSignPlayback()).isTrue();
        assertThat(full.canVerifyWebhooks()).isTrue();
        assertThat(full.cdnOrigin()).isEqualTo("https://vz-test.b-cdn.net");
        assertThat(new BunnyConfig(null, null, null, null, null).isConfigured()).isFalse();
        BunnyConfig merged = new BunnyConfig("12345", "api-secret-1234", "", "", "").withProposed("", "nueva-clave-1234", " ", null, "");
        assertThat(merged.apiKey()).isEqualTo("nueva-clave-1234");
        assertThat(merged.libraryId()).isEqualTo("12345");
    }

    @Test
    void errorsForTheProviderOnlyExposeTheNumericStatus() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        bunny.failWith("POST", "/videos", 503);
        assertThatThrownBy(() -> c.createVideo(config, "X", "")).isInstanceOfSatisfying(BunnyException.class, e -> {
            assertThat(e.status()).isEqualTo(503);
            assertThat(e.getMessage()).doesNotContain("fallo simulado").doesNotContain(FakeBunny.API_KEY);
        });
    }

    @Test
    void timesOutOnSlowAnswers() throws IOException {
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slow.createContext("/", ex -> {
            try { Thread.sleep(1_500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        slow.start();
        try {
            BunnyHttpClient c = client("http://127.0.0.1:" + slow.getAddress().getPort(), Duration.ofMillis(300));
            assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isZero());
        } finally {
            slow.stop(0);
        }
    }

    @Test
    void givesUpWhenTheServerSendsHeadersAndThenStalls() throws Exception {
        HttpServer stall = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        stall.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        stall.createContext("/", ex -> {
            try {
                ex.sendResponseHeaders(200, 1000);
                ex.getResponseBody().write("{\"tot".getBytes());
                ex.getResponseBody().flush();
                release.await();
            } catch (Exception ignored) {
            } finally {
                ex.close();
            }
        });
        stall.start();
        try {
            BunnyHttpClient c = client("http://127.0.0.1:" + stall.getAddress().getPort(), Duration.ofMillis(300));
            long t0 = System.nanoTime();
            assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> {
                assertThat(e.status()).isZero();
                assertThat(e.getMessage()).doesNotContain("tot");
            });
            assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofMillis(1_500));
        } finally {
            release.countDown();
            stall.stop(0);
        }
    }

    @Test
    void cutsAnEndlessBodyAtTheLimit() throws Exception {
        HttpServer endless = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endless.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        endless.createContext("/", ex -> {
            try {
                ex.sendResponseHeaders(200, 0);
                byte[] chunk = new byte[16 * 1024];
                java.util.Arrays.fill(chunk, (byte) ' ');
                for (int i = 0; i < 100_000; i++) ex.getResponseBody().write(chunk);
            } catch (Exception ignored) {
            } finally {
                ex.close();
            }
        });
        endless.start();
        try {
            BunnyHttpClient c = client("http://127.0.0.1:" + endless.getAddress().getPort(), Duration.ofSeconds(3));
            assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> {
                assertThat(e.status()).isZero();
                assertThat(e.getMessage()).contains("demasiado grande");
            });
        } finally {
            endless.stop(0);
        }
    }

    @Test
    void oversizedResponsesUseTheZeroSentinel() throws IOException {
        HttpServer big = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        big.createContext("/", ex -> {
            byte[] body = new byte[300 * 1024];
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        big.start();
        try {
            BunnyHttpClient c = client("http://127.0.0.1:" + big.getAddress().getPort(), Duration.ofSeconds(3));
            assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isZero());
        } finally {
            big.stop(0);
        }
    }

    @Test
    void plainHttpIsOnlyAllowedForLocalhost() {
        assertThatThrownBy(() -> props("http://video.bunnycdn.com", Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> props("ftp://127.0.0.1", Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThat(props("https://video.bunnycdn.com", Duration.ofSeconds(1)).apiBaseUrl()).startsWith("https://");
        assertThat(props("http://localhost:8080", Duration.ofSeconds(1)).apiBaseUrl()).startsWith("http://localhost");
        assertThat(props("http://127.0.0.1:1", Duration.ofSeconds(1)).apiBaseUrl()).startsWith("http://127.0.0.1");
    }
}
