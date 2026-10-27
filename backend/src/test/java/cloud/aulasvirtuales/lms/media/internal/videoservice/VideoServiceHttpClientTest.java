package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class VideoServiceHttpClientTest {

    static final String API_KEY = "vp_test_key_not_real_AAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    static final String VID = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";
    static final String SIGNED_URL = "https://bucket.example.test/vp/" + VID + "/source/original.mp4?X-Amz-Signature=SECRETSIG";

    HttpServer server;
    String base;
    final AtomicReference<String> auth = new AtomicReference<>();
    final AtomicReference<String> accept = new AtomicReference<>();
    final AtomicReference<String> contentType = new AtomicReference<>();
    final AtomicReference<String> lastBody = new AtomicReference<>();
    final AtomicReference<String> lastMethodPath = new AtomicReference<>();

    final VideoServiceConfig config() { return new VideoServiceConfig(base, "https://video.example.test", "prj_X", API_KEY, "ps", "ws", "", "", ""); }

    VideoServiceHttpClient client(Duration timeout) {
        return new VideoServiceHttpClient(new VideoServiceProperties("https://api.example.test", Duration.ofSeconds(2), timeout,
                Duration.ofHours(2), null, null), JsonMapper.builder().build());
    }

    void reply(HttpExchange ex, int status, String body) throws IOException {
        auth.set(ex.getRequestHeaders().getFirst("Authorization"));
        accept.set(ex.getRequestHeaders().getFirst("Accept"));
        contentType.set(ex.getRequestHeaders().getFirst("Content-Type"));
        lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        lastMethodPath.set(ex.getRequestMethod() + " " + ex.getRequestURI());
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
    void stop() { server.stop(0); }

    @Test
    void createUploadSendsBearerAndStrictBodyAndNeverExposesTheUrlInToString() {
        server.createContext("/v1/videos", ex -> reply(ex, 201, "{\"id\":\"" + VID + "\",\"status\":\"awaiting_upload\",\"upload\":{\"protocol\":\"s3-put\","
                + "\"method\":\"PUT\",\"url\":\"" + SIGNED_URL + "\",\"headers\":{\"content-type\":\"video/mp4\"},"
                + "\"expiresAt\":\"2026-10-26T14:00:00Z\",\"maxBytes\":734003200}}"));
        server.start();
        CreateUploadRequest req = new CreateUploadRequest("ext-1", "tenant-1", "Clase 1", "leccion.mp4", 734003200L, "video/mp4", null,
                1234.5, "tenant-1", "item-1", true, "es");

        UploadGrantView g = client(Duration.ofSeconds(3)).createUpload(config(), req);

        assertThat(auth.get()).isEqualTo("Bearer " + API_KEY);
        assertThat(accept.get()).isEqualTo("application/json");
        assertThat(contentType.get()).isEqualTo("application/json");
        assertThat(lastMethodPath.get()).isEqualTo("POST /v1/videos");
        JsonNode sent = JsonMapper.builder().build().readTree(lastBody.get());
        assertThat(sent.path("externalId").asString()).isEqualTo("ext-1");
        assertThat(sent.path("source").path("upload").path("contentType").asString()).isEqualTo("video/mp4");
        assertThat(sent.path("source").path("upload").has("profile")).isFalse();
        assertThat(sent.path("analysis").path("enabled").asBoolean()).isTrue();
        assertThat(sent.path("analysis").path("language").asString()).isEqualTo("es");
        assertThat(sent.path("metadata").path("itemId").asString()).isEqualTo("item-1");
        assertThat(sent.path("uploadTtlSec").asInt()).isEqualTo(86400);
        assertThat(g.videoId()).isEqualTo(VID);
        assertThat(g.url()).isEqualTo(SIGNED_URL);
        assertThat(g.headers()).containsEntry("content-type", "video/mp4");
        assertThat(g.expiresAt()).isEqualTo(Instant.parse("2026-10-26T14:00:00Z"));
        assertThat(g.toString()).doesNotContain("SECRETSIG").doesNotContain("bucket.example");
    }

    @Test
    void createUploadOmitsAnalysisWhenDisabledAndSendsProfileWhenSet() {
        server.createContext("/v1/videos", ex -> reply(ex, 201, "{\"id\":\"" + VID + "\",\"upload\":{\"url\":\"" + SIGNED_URL + "\",\"headers\":{}}}"));
        server.start();
        client(Duration.ofSeconds(3)).createUpload(config(), new CreateUploadRequest("e", "t", "T", "f.mp4", 10L, "video/mp4", "r2-prod", null, "t", "i", false, ""));
        JsonNode sent = JsonMapper.builder().build().readTree(lastBody.get());
        assertThat(sent.has("analysis")).isFalse();
        assertThat(sent.has("durationSec")).isFalse();
        assertThat(sent.path("source").path("upload").path("profile").asString()).isEqualTo("r2-prod");
    }

    @Test
    void getVideoReturnsEmptyOn404AndParsesTheView() {
        server.createContext("/v1/videos/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", ex -> reply(ex, 200, "{\"id\":\"" + VID + "\",\"status\":\"ready\",\"externalId\":\"ext-1\","
                + "\"durationSec\":12.5,\"bytes\":999,\"error\":null,\"unknown\":1,\"analysis\":{\"status\":\"ready\",\"arev\":2,\"error\":{\"code\":\"X_Y\"}},"
                + "\"upload\":{\"expiresAt\":\"2026-10-26T14:00:00Z\"}}"));
        server.createContext("/v1/videos/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2X", ex -> reply(ex, 404, "{\"error\":{\"code\":\"NOT_FOUND\"}}"));
        server.start();
        VideoServiceHttpClient c = client(Duration.ofSeconds(3));

        VideoServiceVideoView v = c.getVideo(config(), VID).orElseThrow();
        assertThat(v.status()).isEqualTo("ready");
        assertThat(v.externalId()).isEqualTo("ext-1");
        assertThat(v.durationSec()).isEqualTo(12.5);
        assertThat(v.bytes()).isEqualTo(999L);
        assertThat(v.errorCode()).isNull();
        assertThat(v.analysisStatus()).isEqualTo("ready");
        assertThat(v.analysisArev()).isEqualTo(2);
        assertThat(v.analysisError()).isEqualTo("X_Y");
        assertThat(v.uploadExpiresAt()).isEqualTo(Instant.parse("2026-10-26T14:00:00Z"));
        assertThat(c.getVideo(config(), "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2X")).isEqualTo(Optional.empty());
    }

    @Test
    void nullAnalysisMeansNone() {
        server.createContext("/v1/videos/" + VID, ex -> reply(ex, 200, "{\"id\":\"" + VID + "\",\"status\":\"processing\",\"analysis\":null,\"durationSec\":null}"));
        server.start();
        VideoServiceVideoView v = client(Duration.ofSeconds(3)).getVideo(config(), VID).orElseThrow();
        assertThat(v.analysisStatus()).isEqualTo("none");
        assertThat(v.analysisArev()).isNull();
        assertThat(v.durationSec()).isNull();
    }

    @Test
    void errorCodeComesFromTheBodyAndTheMessageStaysFixed() {
        server.createContext("/v1/videos/" + VID + "/upload/complete", ex -> reply(ex, 409, "{\"error\":{\"code\":\"UPLOAD_NOT_FOUND\",\"message\":\"secreto-en-cuerpo\"}}"));
        server.start();
        assertThatThrownBy(() -> client(Duration.ofSeconds(3)).completeUpload(config(), VID, 10.0))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("UPLOAD_NOT_FOUND");
                    assertThat(e.getMessage()).doesNotContain("secreto-en-cuerpo").doesNotContain(API_KEY).contains("409");
                });
        assertThat(JsonMapper.builder().build().readTree(lastBody.get()).path("durationSec").asDouble()).isEqualTo(10.0);
    }

    @Test
    void errorWithoutParsableBodyHasEmptyCode() {
        server.createContext("/v1/videos/" + VID + "/upload/renew", ex -> reply(ex, 502, "<html>bad gateway</html>"));
        server.start();
        assertThatThrownBy(() -> client(Duration.ofSeconds(3)).renewUpload(config(), VID))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e.code()).isEmpty();
                });
    }

    @Test
    void completeWithoutDurationSendsNoBody() {
        server.createContext("/v1/videos/" + VID + "/upload/complete", ex -> reply(ex, 202, "{\"id\":\"" + VID + "\",\"status\":\"processing\"}"));
        server.start();
        VideoServiceVideoView v = client(Duration.ofSeconds(3)).completeUpload(config(), VID, null);
        assertThat(v.status()).isEqualTo("processing");
        assertThat(lastBody.get()).isEmpty();
    }

    @Test
    void renewReturnsAFreshGrant() {
        server.createContext("/v1/videos/" + VID + "/upload/renew", ex -> reply(ex, 200, "{\"upload\":{\"url\":\"" + SIGNED_URL + "\",\"headers\":{\"content-type\":\"video/mp4\"},\"expiresAt\":\"2026-10-26T15:00:00Z\"}}"));
        server.start();
        UploadGrantView g = client(Duration.ofSeconds(3)).renewUpload(config(), VID);
        assertThat(g.url()).isEqualTo(SIGNED_URL);
        assertThat(g.videoId()).isEqualTo(VID);
        assertThat(lastMethodPath.get()).isEqualTo("POST /v1/videos/" + VID + "/upload/renew");
    }

    @Test
    void deleteTreatsAMissingVideoAsDone() {
        server.createContext("/v1/videos/" + VID, ex -> reply(ex, 404, "{\"error\":{\"code\":\"NOT_FOUND\"}}"));
        server.start();
        client(Duration.ofSeconds(3)).deleteVideo(config(), VID);
        assertThat(lastMethodPath.get()).isEqualTo("DELETE /v1/videos/" + VID + "?deleteFiles=true");
    }

    @Test
    void deleteFailsOnOtherErrors() {
        server.createContext("/v1/videos/" + VID, ex -> reply(ex, 500, "{}"));
        server.start();
        assertThatThrownBy(() -> client(Duration.ofSeconds(3)).deleteVideo(config(), VID)).isInstanceOf(VideoServiceException.class);
    }

    @Test
    void allowedOriginsRoundTripAndStorageProfiles() {
        server.createContext("/v1/allowed-origins", ex -> reply(ex, 200, "{\"origins\":[\"https://a.example\",\"https://*.b.example\"],\"max\":50}"));
        server.createContext("/v1/storage-profiles", ex -> reply(ex, 200, "{\"profiles\":[{\"name\":\"r2-prod\"},{\"name\":\"s3\"}]}"));
        server.start();
        VideoServiceHttpClient c = client(Duration.ofSeconds(3));
        assertThat(c.getAllowedOrigins(config())).containsExactly("https://a.example", "https://*.b.example");
        c.putAllowedOrigins(config(), List.of("https://z.example"));
        assertThat(lastMethodPath.get()).isEqualTo("PUT /v1/allowed-origins");
        assertThat(JsonMapper.builder().build().readTree(lastBody.get()).path("origins").get(0).asString()).isEqualTo("https://z.example");
        assertThat(c.listStorageProfiles(config())).containsExactly("r2-prod", "s3");
    }

    @Test
    void getAnalysisReturnsArtifactsWithoutLeakingThemInToString() {
        server.createContext("/v1/videos/" + VID + "/analysis", ex -> reply(ex, 200, "{\"id\":\"van_1\",\"status\":\"ready\",\"stage\":\"publish\",\"arev\":3,\"error\":null,"
                + "\"artifacts\":{\"knowledge\":\"https://b.example/k.json?X-Amz-Signature=KSIG\",\"chunks\":\"https://b.example/c.jsonl?X-Amz-Signature=CSIG\","
                + "\"markdown\":\"https://b.example/k.md?X-Amz-Signature=MSIG\"}}"));
        server.start();
        AnalysisView a = client(Duration.ofSeconds(3)).getAnalysis(config(), VID, 3).orElseThrow();
        assertThat(lastMethodPath.get()).isEqualTo("GET /v1/videos/" + VID + "/analysis?arev=3");
        assertThat(a.status()).isEqualTo("ready");
        assertThat(a.arev()).isEqualTo(3);
        assertThat(a.knowledgeUrl()).contains("KSIG");
        assertThat(a.chunksUrl()).contains("CSIG");
        assertThat(a.markdownUrl()).contains("MSIG");
        assertThat(a.toString()).doesNotContain("SIG").doesNotContain("b.example");
    }

    @Test
    void getAnalysisReturnsEmptyOn404() {
        server.createContext("/v1/videos/" + VID + "/analysis", ex -> reply(ex, 404, "{\"error\":{\"code\":\"NOT_FOUND\"}}"));
        server.start();
        assertThat(client(Duration.ofSeconds(3)).getAnalysis(config(), VID, 1)).isEmpty();
    }

    @Test
    void doesNotFollowRedirects() {
        server.createContext("/v1/videos/" + VID, ex -> {
            ex.getResponseHeaders().add("Location", "https://evil.example/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        assertThatThrownBy(() -> client(Duration.ofSeconds(3)).getVideo(config(), VID))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> assertThat(e.status()).isEqualTo(302));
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
        assertThat(client(Duration.ofSeconds(3)).headStatus(base + "/assets/player.js")).isEqualTo(302);
        assertThat(auth.get()).isEqualTo("null");
    }

    @Test
    void rejectsAnOversizedResponseWithAFixedMessage() {
        String huge = "{\"pad\":\"" + "x".repeat(300 * 1024) + "\"}";
        server.createContext("/v1/videos/" + VID, ex -> reply(ex, 200, huge));
        server.start();
        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).getVideo(config(), VID))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.getMessage()).isEqualTo("respuesta del servicio de vídeo demasiado grande");
                });
    }

    @Test
    void enforcesTheTotalDeadlineWithAFixedMessageWithoutTheUrl() {
        server.createContext("/v1/videos/" + VID, ex -> {
            try { Thread.sleep(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            reply(ex, 200, "{}");
        });
        server.start();
        assertThatThrownBy(() -> client(Duration.ofMillis(300)).getVideo(config(), VID))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.getMessage()).isEqualTo("tiempo de espera agotado con el servicio de vídeo");
                    assertThat(e.getMessage()).doesNotContain("127.0.0.1").doesNotContain("http");
                });
    }

    @Test
    void rejectsMalformedVideoIdsWithoutCallingOut() {
        server.start();
        VideoServiceHttpClient c = client(Duration.ofSeconds(1));
        assertThatThrownBy(() -> c.getVideo(config(), "../etc/passwd")).isInstanceOf(VideoServiceException.class);
        assertThatThrownBy(() -> c.deleteVideo(config(), null)).isInstanceOf(VideoServiceException.class);
    }

    @Test
    void invalidApiKeyCharactersGiveAFixedMessage() {
        server.start();
        VideoServiceConfig bad = new VideoServiceConfig(base, "https://d", "p", "vp_bad\nkey", "ps", "ws", "", "", "");
        assertThatThrownBy(() -> client(Duration.ofSeconds(1)).getVideo(bad, VID))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> assertThat(e.getMessage()).doesNotContain("vp_bad"));
    }

    VideoServiceHttpClient downloader(Duration downloadTimeout) {
        return new VideoServiceHttpClient(new VideoServiceProperties("https://api.example.test", Duration.ofSeconds(2), Duration.ofSeconds(2),
                Duration.ofHours(2),
                new VideoServiceProperties.Knowledge(0, 0, 0, downloadTimeout), null), JsonMapper.builder().build());
    }

    @Test
    void downloadArtifactSendsNoCredentialsAndReturnsTheBytes() {
        server.createContext("/artifacts/a/knowledge.json", ex -> reply(ex, 200, "{\"ok\":true}"));
        server.start();
        byte[] got = downloader(Duration.ofSeconds(2)).downloadArtifact(config(), base + "/artifacts/a/knowledge.json?X-Amz-Signature=SECRETSIG", 1024);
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
        assertThatThrownBy(() -> downloader(Duration.ofSeconds(2)).downloadArtifact(config(), base + "/artifacts/a/chunks.jsonl?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> assertThat(e.getMessage())
                        .isEqualTo("artefacto del análisis demasiado grande").doesNotContain("SECRETSIG"));
        assertThat(downloader(Duration.ofSeconds(2)).downloadArtifact(config(), base + "/artifacts/a/chunks.jsonl", 4096)).hasSize(4096);
    }

    @Test
    void downloadArtifactNeverFollowsRedirectsNorLeaksTheUrl() {
        server.createContext("/artifacts/a/knowledge.md", ex -> {
            ex.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        assertThatThrownBy(() -> downloader(Duration.ofSeconds(2)).downloadArtifact(config(), base + "/artifacts/a/knowledge.md?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isEqualTo(302);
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
        assertThatThrownBy(() -> downloader(Duration.ofMillis(300)).downloadArtifact(config(), base + "/artifacts/a/knowledge.json?X-Amz-Signature=SECRETSIG", 1000))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> assertThat(e.getMessage())
                        .isEqualTo("tiempo de espera agotado descargando un artefacto del análisis"));
        assertThatThrownBy(() -> downloader(Duration.ofSeconds(1)).downloadArtifact(config(), "ftp://x/y", 1000)).isInstanceOf(VideoServiceException.class);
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
        VideoServiceHttpClient c = downloader(Duration.ofSeconds(2));
        java.util.concurrent.atomic.AtomicReference<InetAddress[]> answer = new java.util.concurrent.atomic.AtomicReference<>();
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
}
