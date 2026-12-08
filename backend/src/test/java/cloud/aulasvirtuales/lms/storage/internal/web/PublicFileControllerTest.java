package cloud.aulasvirtuales.lms.storage.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import java.io.InputStream;
import java.net.URI;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: PublicFileControllerTest
 *
 * The backend route for public files ({@code GET|HEAD /api/public/files/**}) behaves like the public Worker: only {@code pub/} keys,
 * the same headers, the same 32 MiB cap, and nothing that is not a public key ever reaches the store.
 */
@Import(PublicFileControllerTest.CountingStorageConfig.class)
class PublicFileControllerTest extends AbstractIntegrationTest {

    static final String PUB = "t/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002";
    static final String BASE = "/api/public/files/";

    @Autowired MockMvcTester mvc;
    @Autowired CountingStorage storage;

    @BeforeEach
    void reset() {
        storage.reset();
    }

    private MvcTestResult get(String rawKey) {
        return mvc.get().uri(URI.create(BASE + rawKey)).exchange();
    }

    private static byte[] bytes(int n) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) 7);
        return b;
    }

    @Test
    void servesAPublicObjectWithTheWorkerHeaders() {
        byte[] body = bytes(100);
        storage.put(PUB, "image/png", body);

        MvcTestResult r = get(PUB);

        assertThat(r).hasStatus(200);
        assertThat(r.getResponse().getContentAsByteArray()).isEqualTo(body);
        assertThat(r.getResponse().getHeader("Content-Type")).isEqualTo("image/png");
        assertThat(r.getResponse().getHeader("Content-Length")).isEqualTo("100");
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("public, max-age=3600");
        assertThat(r.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(r.getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo("*");
        assertThat(r.getResponse().getHeader("Content-Security-Policy")).isEqualTo("default-src 'none'; sandbox");
    }

    @Test
    void anObjectWithoutAContentTypeIsServedAsOctetStream() {
        storage.put(PUB, null, bytes(3));

        MvcTestResult r = get(PUB);

        assertThat(r).hasStatus(200);
        assertThat(r.getResponse().getHeader("Content-Type")).isEqualTo("application/octet-stream");
    }

    @Test
    void headReturnsHeadersWithoutBody() {
        storage.put(PUB, "image/png", bytes(100));

        MvcTestResult r = mvc.head().uri(URI.create(BASE + PUB)).exchange();

        assertThat(r).hasStatus(200);
        assertThat(r.getResponse().getHeader("Content-Length")).isEqualTo("100");
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("public, max-age=3600");
        assertThat(r.getResponse().getContentAsByteArray()).isEmpty();
        assertThat(storage.reads.get()).isZero();
    }

    @Test
    void emptyObjectIsServed() {
        storage.put(PUB, "text/plain", new byte[0]);

        MvcTestResult r = get(PUB);

        assertThat(r).hasStatus(200);
        assertThat(r.getResponse().getHeader("Content-Length")).isEqualTo("0");
        assertThat(r.getResponse().getContentAsByteArray()).isEmpty();
    }

    @Test
    void missingObjectIs404() {
        assertThat(get(PUB)).hasStatus(404);
    }

    @Test
    void objectOverTheCapIs404() {
        storage.put(PUB, "image/png", bytes(10));
        storage.reportedSize = PublicFileController.MAX_BYTES + 1;

        assertThat(get(PUB)).hasStatus(404);
        assertThat(storage.reads.get()).isZero();
    }

    @Test
    void storeFailureIs502NoStore() {
        storage.put(PUB, "image/png", bytes(10));
        storage.readFailure = new IllegalStateException("bucket down (simulated)");

        MvcTestResult r = get(PUB);

        assertThat(r).hasStatus(502);
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void storageNotConfiguredIs503NoStore() {
        storage.headFailure = new DomainException(ErrorCode.STORAGE_NOT_CONFIGURED);

        MvcTestResult r = get(PUB);

        assertThat(r).hasStatus(503);
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void postIsNotAllowed() {
        storage.put(PUB, "image/png", bytes(10));

        assertThat(mvc.post().uri(URI.create(BASE + PUB)).exchange()).hasStatus(405);
        assertThat(storage.heads.get()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "t/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002",
            "t/00000000-0000-0000-0000-000000000001/scorm/x/index.html",
            "_platform_healthcheck/x",
            "T/00000000-0000-0000-0000-000000000001/PUB/2026/00000000-0000-0000-0000-000000000002",
            "t/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002/",
            "t/00000000-0000-0000-0000-000000000001/pub/26/00000000-0000-0000-0000-000000000002" })
    void anythingButAPublicKeyIs404WithoutTouchingTheStore(String key) {
        storage.put(key, "image/png", bytes(10));

        assertThat(get(key)).hasStatus(404);
        assertThat(storage.heads.get()).isZero();
        assertThat(storage.reads.get()).isZero();
    }

    static Stream<String> trickedPaths() {
        return Stream.of(
                PUB + "/../../prv/2026/x",
                PUB.replace("/pub/", "/pub/../prv/"),
                PUB.replace("/pub/", "/%70ub/"),
                PUB + "%2e%2e",
                "/" + PUB);
    }

    @ParameterizedTest
    @MethodSource("trickedPaths")
    void trickedPathsNeverReachTheStore(String path) {
        storage.put(PUB, "image/png", bytes(10));

        MvcTestResult r = get(path);

        assertThat(r.getResponse().getStatus()).isIn(400, 404);
        assertThat(storage.heads.get()).isZero();
        assertThat(storage.reads.get()).isZero();
    }

    /** Class: CountingStorage — the in-memory store that counts calls and can fake a size or a failure. */
    static class CountingStorage extends InMemoryObjectStorage {
        final AtomicInteger heads = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        volatile Long reportedSize;
        volatile RuntimeException headFailure;
        volatile RuntimeException readFailure;

        /** Back to an empty store: the bean is shared by every test of the class. */
        void reset() {
            for (String prefix : new String[] {"t/", "T/", "_platform_healthcheck/"}) listKeys(prefix).forEach(this::delete);
            heads.set(0);
            reads.set(0);
            reportedSize = null;
            headFailure = null;
            readFailure = null;
        }

        @Override
        public Optional<ObjectMeta> head(String key) {
            heads.incrementAndGet();
            if (headFailure != null) throw headFailure;
            Optional<ObjectMeta> meta = super.head(key);
            Long size = reportedSize;
            return size == null ? meta : meta.map(m -> new ObjectMeta(size, m.contentType(), m.etag()));
        }

        @Override
        public InputStream read(String key) {
            reads.incrementAndGet();
            if (readFailure != null) throw readFailure;
            return super.read(key);
        }
    }

    @TestConfiguration
    static class CountingStorageConfig {
        @Bean @Primary CountingStorage countingStorage() { return new CountingStorage(); }
    }
}
