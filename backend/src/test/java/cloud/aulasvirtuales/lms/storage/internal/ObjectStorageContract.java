package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.ObjectStorage.CopyUnsupportedException;
import cloud.aulasvirtuales.lms.storage.ObjectStorage.MissingObjectException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Class: ObjectStorageContract
 *
 * Behaviours every S3-compatible provider must show for {@link S3ObjectStorage} to work. One subclass per target
 * (MinIO container, real bucket) supplies the connection through {@link #props()}. Each test works under its own
 * {@code _contract/<uuid>/} folder, which is removed afterwards.
 */
abstract class ObjectStorageContract {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    Path tmp;

    ObjectStorage storage;
    String prefix;

    /**
     * Function: props
     *
     * Returns:
     *
     *    Connection settings of the target under test; the bucket must already exist.
     */
    protected abstract StorageProperties props();

    @BeforeEach
    void setUp() {
        StorageProperties props = props();
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(props);
        storage = new S3ObjectStorage(new S3Clients(config), config, "http://localhost:8080/api/public/files");
        prefix = "_contract/" + UUID.randomUUID() + "/";
    }

    @AfterEach
    void cleanUp() {
        if (storage == null) return;
        storage.deleteAll(storage.listKeys(prefix));
    }

    // ---- helpers ----

    private HttpResponse<byte[]> presignedPut(String key, String type, byte[] body) throws Exception {
        String url = storage.presignPut(key, type, body.length, TTL);
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        storage.putHeaders(type).forEach(req::header);
        return HTTP.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> get(String url, String... headers) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).GET();
        if (headers.length > 0) req.headers(headers);
        return HTTP.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private void put(String key, String type, byte[] body) {
        storage.putStream(key, type, new ByteArrayInputStream(body), body.length);
    }

    private static byte[] bytes(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (i * 31 + 7);
        return b;
    }

    private byte[] readAll(String key) throws IOException {
        try (InputStream in = storage.read(key)) {
            return in.readAllBytes();
        }
    }

    // ---- presigned URLs ----

    @Test
    void presignedPutThenHeadReturnsSizeAndType() throws Exception {
        byte[] body = bytes(1234);
        String key = prefix + "put.bin";

        assertThat(presignedPut(key, "application/octet-stream", body).statusCode()).isEqualTo(200);

        ObjectStorage.ObjectMeta meta = storage.head(key).orElseThrow();
        assertThat(meta.sizeBytes()).isEqualTo(1234);
        assertThat(meta.contentType()).isEqualTo("application/octet-stream");
    }

    @Test
    void presignedPutTwiceIsRejectedWhenConditional() throws Exception {
        Assumptions.assumeTrue(props().conditionalPut(), "conditional PUT is off for this target");
        byte[] body = bytes(64);
        String key = prefix + "twice.bin";
        String url = storage.presignPut(key, "text/plain", body.length, TTL);

        HttpResponse<byte[]> first = putTo(url, body);
        HttpResponse<byte[]> second = putTo(url, body);

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(second.statusCode()).isEqualTo(412);
    }

    private HttpResponse<byte[]> putTo(String url, byte[] body) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        storage.putHeaders("text/plain").forEach(req::header);
        return HTTP.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void presignedGetReturnsBytes() throws Exception {
        byte[] body = bytes(500);
        String key = prefix + "get.bin";
        put(key, "application/octet-stream", body);

        HttpResponse<byte[]> r = get(storage.presignGet(key, TTL));

        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).isEqualTo(body);
    }

    @Test
    void presignedGetCarriesContentDisposition() throws Exception {
        String key = prefix + "disposition.txt";
        put(key, "text/plain", bytes(10));
        String disposition = "attachment; filename=\"report.txt\"";

        HttpResponse<byte[]> r = get(storage.presignGet(key, TTL, disposition));

        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Disposition")).contains(disposition);
    }

    @Test
    void rangeIsHonoured() throws Exception {
        byte[] body = bytes(100);
        String key = prefix + "range.bin";
        put(key, "application/octet-stream", body);

        HttpResponse<byte[]> r = get(storage.presignGet(key, TTL), "Range", "bytes=2-5");

        assertThat(r.statusCode()).isEqualTo(206);
        assertThat(r.body()).isEqualTo(java.util.Arrays.copyOfRange(body, 2, 6));
    }

    // ---- missing keys ----

    @Test
    void headOfMissingKeyIsEmpty() {
        assertThat(storage.head(prefix + "missing")).isEmpty();
    }

    @Test
    void readOfMissingKeyThrowsMissingObject() {
        assertThatThrownBy(() -> storage.read(prefix + "missing")).isInstanceOf(MissingObjectException.class);
    }

    // ---- listing and deleting ----

    @Test
    void listKeysReturnsOnlyThePrefix() {
        put(prefix + "in/a", "text/plain", bytes(1));
        put(prefix + "in/b", "text/plain", bytes(1));
        put(prefix + "in/c/d", "text/plain", bytes(1));
        put(prefix + "out", "text/plain", bytes(1));

        List<String> keys = storage.listKeys(prefix + "in/");

        assertThat(keys).containsExactlyInAnyOrder(prefix + "in/a", prefix + "in/b", prefix + "in/c/d");
    }

    @Test
    void listKeysRejectsBlankPrefix() {
        assertThatThrownBy(() -> storage.listKeys("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.listKeys("  ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deleteAllRemovesEveryKey() {
        put(prefix + "a", "text/plain", bytes(1));
        put(prefix + "b", "text/plain", bytes(1));
        put(prefix + "c/d", "text/plain", bytes(1));

        storage.deleteAll(storage.listKeys(prefix));

        assertThat(storage.listKeys(prefix)).isEmpty();
    }

    @Test
    void deleteIsIdempotent() {
        String key = prefix + "gone";
        put(key, "text/plain", bytes(1));

        storage.delete(key);

        assertThatCode(() -> storage.delete(key)).doesNotThrowAnyException();
        assertThat(storage.head(key)).isEmpty();
    }

    // ---- files and streams ----

    @Test
    void uploadAndDownloadRoundTripAFile() throws Exception {
        byte[] body = bytes(4096);
        Path source = Files.write(tmp.resolve("source.bin"), body);
        Path target = tmp.resolve("target.bin");
        String key = prefix + "file.bin";

        storage.upload(key, "application/octet-stream", source);
        storage.download(key, target);

        assertThat(Files.readAllBytes(target)).isEqualTo(body);
    }

    @Test
    void putStreamSinglePut() {
        String key = prefix + "single.bin";

        storage.putStream(key, "application/octet-stream", new ByteArrayInputStream(bytes(1024)), 1024);

        assertThat(storage.head(key).orElseThrow().sizeBytes()).isEqualTo(1024);
    }

    @Test
    void putStreamMultipartWithUnknownLength() {
        int size = 17 * 1024 * 1024;   // one full 16 MiB part plus a 1 MiB tail
        String key = prefix + "multipart.bin";

        storage.putStream(key, "application/octet-stream", new ByteArrayInputStream(bytes(size)), -1);

        assertThat(storage.head(key).orElseThrow().sizeBytes()).isEqualTo(size);
    }

    // ---- copy and bucket-addressed operations ----

    @Test
    void copyObjectWithinTheBucketOrReportsUnsupported() {
        String src = prefix + "src.bin";
        String dst = prefix + "dst.bin";
        put(src, "application/octet-stream", bytes(300));

        try {
            storage.copyObject(props().bucket(), src, dst, "image/png");
        } catch (CopyUnsupportedException unsupported) {
            // a provider may legitimately refuse (the platform then streams the bytes instead): reported as skipped, not passed
            Assumptions.abort("CopyObject within the bucket is not supported by this provider");
        }

        ObjectStorage.ObjectMeta meta = storage.head(dst).orElseThrow();
        assertThat(meta.contentType()).isEqualTo("image/png");
        assertThat(meta.sizeBytes()).isEqualTo(300);
    }

    @Test
    void headObjectGetObjectDeleteObjectOnTheOwnBucket() throws Exception {
        byte[] body = bytes(256);
        String bucket = props().bucket();
        String key = prefix + "own.bin";
        put(key, "application/octet-stream", body);

        assertThat(storage.headObject(bucket, key).orElseThrow().sizeBytes()).isEqualTo(256);
        try (InputStream in = storage.getObject(bucket, key)) {
            assertThat(in.readAllBytes()).isEqualTo(body);
        }
        storage.deleteObject(bucket, key);
        assertThat(storage.headObject(bucket, key)).isEmpty();
    }

    @Test
    void headBucketSucceeds() {
        assertThat(storage.headBucket(props().bucket())).isTrue();
    }

    @Test
    void keysWithSpacesPlusAndUnicodeRoundTrip() throws Exception {
        byte[] body = bytes(77);
        String key = prefix + "Módulo 1/a+b (c).txt";

        put(key, "text/plain", body);

        assertThat(storage.head(key).orElseThrow().sizeBytes()).isEqualTo(77);
        assertThat(readAll(key)).isEqualTo(body);
        assertThat(storage.listKeys(prefix)).contains(key);
    }
}
