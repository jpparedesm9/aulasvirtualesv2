package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Year;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Import(AssetImportTest.MemoryStorage.class)
@TestPropertySource(properties = {"app.storage.edge.base-url=https://media.test", "app.storage.edge.signing-key=test-signing-key"})
class AssetImportTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String INBOX = "rtk-inbox";
    static final String SOURCE_KEY = "tenant/event/grabacion.mp4";

    @Autowired Assets assets;
    @Autowired AssetRepository repo;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformTransactionManager txManager;

    TestFixtures.ProvisionedTenant t;
    HttpServer server;
    volatile CountDownLatch stall = new CountDownLatch(1);

    @BeforeEach
    void seed() {
        t = fixtures.provision("aimp");
        storage.copyUnsupported(false);
        storage.copyFails(false);
        stall.countDown();
        stall = new CountDownLatch(1);
        storage.failDeletes(false);
    }

    @AfterEach
    void stopServer() {
        stall.countDown();   // suelta los manejadores que simulan un servidor mudo
        if (server != null) server.stop(0);
    }

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    ImportRequest video() {
        return new ImportRequest("Clase 1: recap (grabación).mp4", "video/mp4", AssetPurpose.COURSE_VIDEO, UploadRequest.Visibility.PRIVATE, t.adminUserId());
    }

    long assetCount() { return as(() -> repo.count()); }

    String storageKey(UUID assetId) { return as(() -> repo.findById(assetId).orElseThrow().getStorageKey()); }

    static byte[] bytes(int n) {
        byte[] b = new byte[n];
        new Random(42).nextBytes(b);
        return b;
    }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    // ---- importFromBucket ----

    @Test
    void importFromBucketCreatesReadyAssetWithCanonicalKey() {
        byte[] data = bytes(2048);
        storage.putIn(INBOX, SOURCE_KEY, "application/octet-stream", data);

        AssetView v = as(() -> assets.importFromBucket(INBOX, SOURCE_KEY, video()));

        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.sizeBytes()).isEqualTo(2048);
        assertThat(v.purpose()).isEqualTo("COURSE_VIDEO");
        assertThat(v.visibility()).isEqualTo("PRIVATE");
        assertThat(v.ownerUserId()).isEqualTo(t.adminUserId());
        assertThat(v.originalFilename()).isEqualTo("Clase_1__recap__grabaci_n_.mp4");
        String key = storageKey(v.id());
        assertThat(key).matches("^t/" + t.tenantId() + "/prv/" + Year.now() + "/" + v.id() + "$");
        assertThat(storage.bytes(key)).isEqualTo(data);
        assertThat(storage.contentType(key)).isEqualTo("video/mp4");   // el tipo del asset, no el que puso quien escribió en la bandeja
        assertThat(storage.existsIn(INBOX, SOURCE_KEY)).as("origen borrado").isFalse();
        assertThat(storage.serverSideCopies()).isGreaterThan(0);
        assertThat(as(() -> assets.find(v.id()))).isPresent();
    }

    @Test
    void importFromBucketMissingSourceIs404AndCreatesNoAsset() {
        int before = storage.count();
        long assetsBefore = assetCount();

        assertThatThrownBy(() -> as(() -> assets.importFromBucket(INBOX, "no/existe.mp4", video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));

        assertThat(assetCount()).isEqualTo(assetsBefore);
        assertThat(storage.count()).isEqualTo(before);
    }

    @Test
    void importFromBucketFallsBackToStreamingWhenCopyUnsupported() {
        byte[] data = bytes(4096);
        storage.putIn(INBOX, SOURCE_KEY, "application/octet-stream", data);
        storage.copyUnsupported(true);
        int streamed = storage.streamPuts();

        AssetView v = as(() -> assets.importFromBucket(INBOX, SOURCE_KEY, video()));

        assertThat(storage.streamPuts()).isEqualTo(streamed + 1);
        assertThat(v.status()).isEqualTo("READY");
        assertThat(storage.bytes(storageKey(v.id()))).isEqualTo(data);
        assertThat(storage.existsIn(INBOX, SOURCE_KEY)).isFalse();
    }

    @Test
    void importFromBucketDeletesSourceAndSurvivesDeleteFailure() {
        storage.putIn(INBOX, SOURCE_KEY, null, bytes(512));
        storage.failDeletes(true);   // la bandeja no se deja borrar: la importación ya está hecha y no se revierte ni lanza

        AssetView v = as(() -> assets.importFromBucket(INBOX, SOURCE_KEY, video()));

        assertThat(v.status()).isEqualTo("READY");
        assertThat(storage.exists(storageKey(v.id()))).isTrue();
        assertThat(storage.existsIn(INBOX, SOURCE_KEY)).isTrue();
    }

    @Test
    void importFromBucketRemovesDestinationWhenInsertFails() {
        storage.putIn(INBOX, SOURCE_KEY, null, bytes(512));
        int before = storage.count();
        long assetsBefore = assetCount();
        // un dueño que no existe viola la FK al insertar, cuando el objeto ya está copiado
        ImportRequest orphanOwner = new ImportRequest("g.mp4", "video/mp4", AssetPurpose.COURSE_VIDEO, UploadRequest.Visibility.PRIVATE, UUID.randomUUID());

        assertThatThrownBy(() -> as(() -> assets.importFromBucket(INBOX, SOURCE_KEY, orphanOwner))).isInstanceOf(RuntimeException.class);

        assertThat(storage.count()).as("el destino se limpia").isEqualTo(before);
        assertThat(storage.existsIn(INBOX, SOURCE_KEY)).as("el origen se conserva para reintentar").isTrue();
        assertThat(assetCount()).isEqualTo(assetsBefore);
    }

    @Test
    void importFromBucketAppliesTheSameTypeAndVisibilityRulesAsUploads() {
        storage.putIn(INBOX, SOURCE_KEY, null, bytes(16));
        assertThatThrownBy(() -> as(() -> assets.importFromBucket(INBOX, SOURCE_KEY,
                new ImportRequest("a.exe", "application/x-msdownload", AssetPurpose.COURSE_VIDEO, UploadRequest.Visibility.PRIVATE, null))))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThatThrownBy(() -> as(() -> assets.importFromBucket(INBOX, SOURCE_KEY,
                new ImportRequest("a.mp4", "video/mp4", AssetPurpose.COURSE_VIDEO, UploadRequest.Visibility.PUBLIC, null))))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThat(storage.existsIn(INBOX, SOURCE_KEY)).isTrue();
    }

    @Test
    void streamUrlWorksForImportedAsset() {
        storage.putIn(INBOX, SOURCE_KEY, null, bytes(64));
        AssetView v = as(() -> assets.importFromBucket(INBOX, SOURCE_KEY, video()));
        String key = storageKey(v.id());

        Assets.StreamUrl s = as(() -> assets.streamUrl(v.id()));

        assertThat(s.url()).startsWith("https://media.test/v/" + key + "?exp=");
        long exp = Long.parseLong(s.url().replaceAll(".*exp=(\\d+).*", "$1"));
        assertThat(s.url()).endsWith("&sig=" + EdgeUrlSigner.sign("test-signing-key", key, exp));
    }

    // ---- bucketReachable ----

    @Test
    void bucketReachableFalseOnError() {
        storage.unreachable("bucket-roto");
        assertThat(assets.bucketReachable("bucket-roto")).isFalse();
        assertThat(assets.bucketReachable("bucket-sano")).isTrue();
    }

    // ---- importFromUrl ----

    /** El https obligatorio solo se relaja, en el importador de pruebas, hacia el propio equipo: la prueba usa un servidor local en http. */
    AssetImporter importer(long cap) { return importer(cap, Duration.ofSeconds(30)); }

    AssetImporter importer(long cap, Duration totalTimeout) {
        return new AssetImporter(repo, storage, new TransactionTemplate(txManager), cap, Duration.ofSeconds(5), totalTimeout, true);
    }

    URI serve(String path, int status, byte[] body, boolean declareLength, String location) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, ex -> {
            if (location != null) ex.getResponseHeaders().add("Location", location);
            if (body == null) {
                ex.sendResponseHeaders(status, -1);
            } else {
                ex.sendResponseHeaders(status, declareLength ? body.length : 0);   // 0 = chunked, sin Content-Length
                try (OutputStream out = ex.getResponseBody()) { out.write(body); } catch (IOException ignored) { /* el cliente cortó */ }
            }
            ex.close();
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    @Test
    void importFromUrlStreamsToCanonicalKey() throws Exception {
        byte[] data = bytes(1024 * 1024);
        URI url = serve("/rec.mp4", 200, data, true, null);

        UUID id = as(() -> importer(5L << 30).fromUrl(url, video())).getId();

        String key = storageKey(id);
        assertThat(key).matches("^t/" + t.tenantId() + "/prv/\\d{4}/" + id + "$");
        assertThat(storage.bytes(key)).isEqualTo(data);
        assertThat(storage.contentType(key)).isEqualTo("video/mp4");
        AssetView v = as(() -> assets.find(id)).orElseThrow();
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.sizeBytes()).isEqualTo(data.length);
    }

    @Test
    void importFromUrlAcceptsAChunkedResponseUnderTheCap() throws Exception {
        byte[] data = bytes(10_000);
        URI url = serve("/rec.mp4", 200, data, false, null);

        UUID id = as(() -> importer(1L << 20).fromUrl(url, video())).getId();

        assertThat(storage.bytes(storageKey(id))).isEqualTo(data);
    }

    @Test
    void importFromUrlRejectsNonHttpsNonLoopback() {
        int before = storage.count();
        // con la configuración real (la del bean) ni siquiera el propio equipo vale por http
        for (String u : new String[]{"http://example.com/rec.mp4", "http://127.0.0.1:9/rec.mp4", "ftp://example.com/rec.mp4", "file:///etc/passwd"}) {
            assertThatThrownBy(() -> as(() -> assets.importFromUrl(URI.create(u), video())))
                    .as(u).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));
        }
        // y el importador de pruebas, que sí admite http local, rechaza el http que no es local
        assertThatThrownBy(() -> as(() -> importer(1L << 20).fromUrl(URI.create("http://example.com/rec.mp4"), video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));
        assertThatThrownBy(() -> as(() -> importer(1L << 20).fromUrl(URI.create("http://127.0.0.1.example.com/rec.mp4"), video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));
        assertThat(storage.count()).isEqualTo(before);
    }

    @Test
    void importFromUrlRejectsRedirects() throws Exception {
        int before = storage.count();
        long assetsBefore = assetCount();
        AtomicInteger redirectHits = new AtomicInteger();
        AtomicInteger targetHits = new AtomicInteger();
        byte[] valid = bytes(2048);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rec.mp4", ex -> {
            redirectHits.incrementAndGet();
            ex.getResponseHeaders().add("Location", "/real.mp4");   // relativo: el mismo servidor local
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/real.mp4", ex -> {   // si se siguiera la redirección, esto sería una descarga válida
            targetHits.incrementAndGet();
            ex.sendResponseHeaders(200, valid.length);
            try (OutputStream out = ex.getResponseBody()) { out.write(valid); }
            ex.close();
        });
        server.start();
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/rec.mp4");

        assertThatThrownBy(() -> as(() -> importer(1L << 20).fromUrl(url, video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));

        assertThat(redirectHits.get()).isEqualTo(1);
        assertThat(targetHits.get()).as("la redirección no se sigue").isZero();
        assertThat(storage.count()).isEqualTo(before);
        assertThat(assetCount()).isEqualTo(assetsBefore);
    }

    @Test
    void importFromUrlRejectsNon200() throws Exception {
        URI url = serve("/rec.mp4", 404, "nope".getBytes(), true, null);
        assertThatThrownBy(() -> as(() -> importer(1L << 20).fromUrl(url, video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void importFromUrlRejectsADeclaredLengthOverTheCapWithoutStoring() throws Exception {
        int before = storage.count();
        URI url = serve("/rec.mp4", 200, bytes(4096), true, null);

        assertThatThrownBy(() -> as(() -> importer(1024).fromUrl(url, video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));

        assertThat(storage.count()).isEqualTo(before);
    }

    @Test
    void importFromUrlEnforcesSizeCapWithoutContentLength() throws Exception {
        int before = storage.count();
        long assetsBefore = assetCount();
        URI url = serve("/rec.mp4", 200, bytes(64 * 1024), false, null);

        assertThatThrownBy(() -> as(() -> importer(1024).fromUrl(url, video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));

        assertThat(storage.count()).as("sin objeto parcial").isEqualTo(before);
        assertThat(assetCount()).isEqualTo(assetsBefore);
    }

    @Test
    @Timeout(30)
    void importFromUrlAbortsAStalledBodyAtTheTotalDeadline() throws Exception {
        int before = storage.count();
        long assetsBefore = assetCount();
        byte[] first = bytes(100);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rec.mp4", ex -> {
            ex.sendResponseHeaders(200, 1000);   // promete 1000 bytes, manda 100 y se queda mudo sin cerrar
            OutputStream out = ex.getResponseBody();
            out.write(first);
            out.flush();
            try { stall.await(); } catch (InterruptedException ignored) { /* fin de la prueba */ }
            ex.close();
        });
        server.start();
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/rec.mp4");

        long start = System.nanoTime();
        assertThatThrownBy(() -> as(() -> importer(1L << 20, Duration.ofSeconds(1)).fromUrl(url, video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).as("el plazo corta una lectura bloqueada").isLessThan(Duration.ofSeconds(8));
        assertThat(storage.count()).isEqualTo(before);
        assertThat(assetCount()).isEqualTo(assetsBefore);
    }

    @Test
    @Timeout(30)
    void importFromUrlAbortsAServerThatNeverSendsTheBodyAndHasNoContentLength() throws Exception {
        int before = storage.count();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rec.mp4", ex -> {
            ex.sendResponseHeaders(200, 0);   // chunked, sin un solo byte de cuerpo; un fin de flujo por cierre NO puede pasar por copia completa
            ex.getResponseBody().flush();
            try { stall.await(); } catch (InterruptedException ignored) { /* fin de la prueba */ }
            ex.close();
        });
        server.start();
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/rec.mp4");

        assertThatThrownBy(() -> as(() -> importer(1L << 20, Duration.ofSeconds(1)).fromUrl(url, video())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));

        assertThat(storage.count()).isEqualTo(before);
    }

    @Test
    void importFromBucketDoesNotStreamWhenTheCopyFailsForAnotherReason() {
        storage.putIn(INBOX, SOURCE_KEY, null, bytes(256));
        storage.copyFails(true);
        int streamed = storage.streamPuts();
        int before = storage.count();

        assertThatThrownBy(() -> as(() -> assets.importFromBucket(INBOX, SOURCE_KEY, video()))).isInstanceOf(IllegalStateException.class);

        assertThat(storage.streamPuts()).isEqualTo(streamed);
        assertThat(storage.count()).isEqualTo(before);
        assertThat(storage.existsIn(INBOX, SOURCE_KEY)).isTrue();
    }
}
