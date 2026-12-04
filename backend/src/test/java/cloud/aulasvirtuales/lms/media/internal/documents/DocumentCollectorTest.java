package cloud.aulasvirtuales.lms.media.internal.documents;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.DocumentConversionFailed;
import cloud.aulasvirtuales.lms.media.DocumentConversionRequest;
import cloud.aulasvirtuales.lms.media.DocumentConversionView;
import cloud.aulasvirtuales.lms.media.DocumentConversions;
import cloud.aulasvirtuales.lms.media.DocumentConverted;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.DocumentsTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;

class DocumentCollectorTest extends AbstractIntegrationTest {

    static final int MIB = 1024 * 1024;

    static class Events {
        final List<DocumentConverted> converted = new CopyOnWriteArrayList<>();
        final List<DocumentConversionFailed> failed = new CopyOnWriteArrayList<>();

        @EventListener void on(DocumentConverted e) { converted.add(e); }
        @EventListener void on(DocumentConversionFailed e) { failed.add(e); }
    }

    @TestConfiguration
    static class Doubles {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
        @Bean Events documentEvents() { return new Events(); }
    }

    @Autowired DocumentConversions conversions;
    @Autowired DocumentCollector collector;
    @Autowired DocumentJobStore store;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;
    @Autowired Events events;

    final FakeVideoService fake = FakeVideoService.get();
    UUID actor;
    JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        fake.reset();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM media_document_job");
        actor = BunnyTestSettings.rootId(dataSource);
        DocumentsTestSettings.configure(settings, actor, fake.baseUrl());
        events.converted.clear();
        events.failed.clear();
        storage.failDeletes(false);
        storage.failPuts(false);
    }

    @AfterEach
    void clear() {
        DocumentsTestSettings.clear(settings, actor);
    }

    record Job(DocumentConversionView view, String remoteId) {
        UUID id() { return view.id(); }
        String prefix() { return view.storagePrefix(); }
    }

    Job submit(UUID tenantId) {
        DocumentConversionView v = conversions.request(new DocumentConversionRequest("apuntes.pdf", "application/pdf", 3,
                new ByteArrayResource(new byte[] {1, 2, 3}), tenantId, "ref-1", true));
        assertThat(v.status()).isEqualTo("PROCESSING");
        return new Job(v, jdbc.queryForObject("SELECT remote_id FROM media_document_job WHERE id = ?", String.class, v.id()));
    }

    static String image(int n) { return "images/extracted/%064x.png".formatted(n); }

    static Map<String, byte[]> images(int count) {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) m.put(image(i), new byte[] {(byte) i, (byte) (i >> 8)});
        return m;
    }

    void ready(Job j, Map<String, byte[]> images) {
        fake.setDocument(j.remoteId(), "ready", 4, "{\"pages\":[]}", "# Título\n", images);
    }

    /** As if the time to check them again had come. */
    int tickNow() {
        jdbc.update("UPDATE media_document_job SET next_check_at = now() WHERE status = 'PROCESSING'");
        return collector.tick();
    }

    Map<String, Object> row(UUID id) { return jdbc.queryForMap("SELECT * FROM media_document_job WHERE id = ?", id); }

    long deletesOf(Job j) { return fake.count("DELETE", "/v1/documents/" + j.remoteId()); }

    @Test
    void readyJobIsStoredAndEventPublished() {
        Job j = submit(null);
        Map<String, byte[]> images = images(2);
        ready(j, images);

        assertThat(tickNow()).isEqualTo(1);

        assertThat(storage.listKeys(j.prefix())).containsExactlyInAnyOrder(j.prefix() + "document.md", j.prefix() + "document.json",
                j.prefix() + "images/" + "%064x.png".formatted(0), j.prefix() + "images/" + "%064x.png".formatted(1));
        assertThat(storage.bytes(j.prefix() + "document.md")).isEqualTo("# Título\n".getBytes(StandardCharsets.UTF_8));
        assertThat(storage.bytes(j.prefix() + "document.json")).isEqualTo("{\"pages\":[]}".getBytes(StandardCharsets.UTF_8));
        assertThat(storage.bytes(j.prefix() + "images/" + "%064x.png".formatted(1))).isEqualTo(images.get(image(1)));
        DocumentConversionView v = conversions.find(j.id(), null).orElseThrow();
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.pages()).isEqualTo(4);
        assertThat(v.scannedPages()).isEqualTo(1);
        assertThat(v.imageCount()).isEqualTo(2);
        assertThat(v.warnings()).containsExactly("OCR_SKIPPED: pages 1");
        assertThat(v.finishedAt()).isNotNull();
        assertThat(events.converted).singleElement().satisfies(e -> {
            assertThat(e.jobId()).isEqualTo(j.id());
            assertThat(e.reference()).isEqualTo("ref-1");
            assertThat(e.pages()).isEqualTo(4);
            assertThat(e.ocr()).isTrue();
            assertThat(e.markdownKey()).isEqualTo(j.prefix() + "document.md");
            assertThat(e.jsonKey()).isEqualTo(j.prefix() + "document.json");
            assertThat(e.images()).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "vp-docs/" + j.remoteId() + "/r1/" + image(0), j.prefix() + "images/" + "%064x.png".formatted(0),
                    "vp-docs/" + j.remoteId() + "/r1/" + image(1), j.prefix() + "images/" + "%064x.png".formatted(1)));
        });
        assertThat(deletesOf(j)).isEqualTo(1);
        assertThat(fake.documents().getFirst().filesDeleted).isTrue();
        assertThat(row(j.id()).get("remote_deleted")).isEqualTo(true);
    }

    @Test
    void everyStoredKeyContainsPrv() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("doccol");
        Job platform = submit(null);
        Job tenant = submit(t.tenantId());
        ready(platform, images(1));
        ready(tenant, images(1));
        List<String> before = new ArrayList<>(storage.listKeys("platform/"));
        before.addAll(storage.listKeys("t/"));
        int objects = storage.count();

        assertThat(tickNow()).isEqualTo(2);

        List<String> written = new ArrayList<>(storage.listKeys("platform/"));
        written.addAll(storage.listKeys("t/"));
        written.removeAll(before);
        assertThat(storage.count() - objects).isEqualTo(written.size());
        assertThat(written).hasSize(6).allSatisfy(k -> assertThat(k).contains("/prv/"));
        assertThat(tenant.prefix()).isEqualTo("t/" + t.tenantId() + "/prv/documents/" + tenant.id() + "/");
        assertThat(storage.listKeys(tenant.prefix())).hasSize(3);
    }

    @Test
    void foreignImageNameFailsTheJob() {
        Job j = submit(null);
        Map<String, byte[]> images = images(1);
        images.put("images/extracted/../../x.png", new byte[] {1});
        ready(j, images);

        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("status")).isEqualTo("FAILED");
        assertThat(row(j.id()).get("error_code")).isEqualTo("OUTPUT_INVALID");
        assertThat(storage.listKeys(j.prefix())).isEmpty();
        assertThat(events.converted).isEmpty();
        assertThat(events.failed).singleElement().satisfies(e -> assertThat(e.errorCode()).isEqualTo("OUTPUT_INVALID"));
        assertThat(deletesOf(j)).isEqualTo(1);
    }

    @Test
    void failedRemoteStoresCodeAndDeletes() {
        Job j = submit(null);
        fake.failDocument(j.remoteId(), "EXTRACTION_FAILED", "could not read the file");

        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("status")).isEqualTo("FAILED");
        assertThat(row(j.id()).get("error_code")).isEqualTo("EXTRACTION_FAILED");
        assertThat(row(j.id()).get("error_message")).isEqualTo("could not read the file");
        assertThat(events.failed).singleElement().satisfies(e -> {
            assertThat(e.jobId()).isEqualTo(j.id());
            assertThat(e.reference()).isEqualTo("ref-1");
            assertThat(e.errorCode()).isEqualTo("EXTRACTION_FAILED");
        });
        assertThat(deletesOf(j)).isEqualTo(1);
    }

    @Test
    void remoteErrorMessageIsStoredWithoutUrls() {
        Job j = submit(null);
        fake.failDocument(j.remoteId(), "EXTRACTION_FAILED",
                "fetch https://objects.example.test/a.pdf?X-Amz-Signature=abc123 failed " + "x".repeat(600));

        tickNow();

        String message = (String) row(j.id()).get("error_message");
        assertThat(message).startsWith("fetch <url> failed").hasSize(500).doesNotContain("X-Amz").doesNotContain("abc123");
    }

    @Test
    void noWebhookStillFinishes() {
        Job j = submit(null);
        assertThat(collector.tick()).isZero();   // not due yet
        jdbc.update("UPDATE media_document_job SET next_check_at = now() - interval '1 second'");
        assertThat(collector.tick()).isZero();   // still processing
        assertThat(row(j.id()).get("lease_token")).isNull();
        assertThat(jdbc.queryForObject("SELECT next_check_at > now() FROM media_document_job", Boolean.class)).isTrue();

        ready(j, images(0));
        jdbc.update("UPDATE media_document_job SET next_check_at = now() - interval '1 second'");

        assertThat(collector.tick()).isEqualTo(1);
        assertThat(row(j.id()).get("status")).isEqualTo("READY");
    }

    @Test
    void checksSpreadOutAsTheJobAges() {
        Job j = submit(null);
        for (int[] ageAndDelay : new int[][] {{1, 15}, {5, 30}, {20, 60}, {60, 300}}) {
            jdbc.update("UPDATE media_document_job SET submitted_at = now() - make_interval(mins => ?)", ageAndDelay[0]);
            tickNow();
            Integer delay = jdbc.queryForObject("SELECT round(extract(epoch FROM next_check_at - updated_at))::int "
                    + "FROM media_document_job WHERE id = ?", Integer.class, j.id());
            assertThat(delay).as("age %d min", ageAndDelay[0]).isEqualTo(ageAndDelay[1]);
        }
    }

    @Test
    void aWebhookDuringTheCheckIsNotLost() {
        Job j = submit(null);
        jdbc.update("UPDATE media_document_job SET next_check_at = now()");
        UUID token = UUID.randomUUID();
        assertThat(store.lease(token)).extracting(DocumentJob::id).containsExactly(j.id());

        assertThat(store.markDue(j.remoteId())).isEqualTo(1);   // the notice arrives while the job is held
        store.reschedule(j.id(), token, Duration.ofMinutes(5), 0);

        assertThat(jdbc.queryForObject("SELECT next_check_at <= now() FROM media_document_job", Boolean.class)).isTrue();
    }

    @Test
    void deadlineFailsAndCancels() {
        Job j = submit(null);
        jdbc.update("UPDATE media_document_job SET submitted_at = now() - interval '2 hours 1 minute'");

        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("status")).isEqualTo("FAILED");
        assertThat(row(j.id()).get("error_code")).isEqualTo("TIMEOUT");
        assertThat(fake.documentDeleted(j.remoteId())).isTrue();
        assertThat(events.failed).hasSize(1);
    }

    @Test
    void deadlineAppliesWithoutAConnectionAndWithoutCallingTheService() {
        Job j = submit(null);
        DocumentsTestSettings.clear(settings, actor);
        int calls = fake.requests().size();
        assertThat(tickNow()).isZero();

        jdbc.update("UPDATE media_document_job SET submitted_at = now() - interval '3 hours'");
        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("error_code")).isEqualTo("TIMEOUT");
        assertThat(row(j.id()).get("remote_deleted")).isEqualTo(false);
        assertThat(fake.requests()).hasSize(calls);
    }

    @Test
    void tenFailuresFailTheJob() {
        Job j = submit(null);
        fake.failWith("GET", "/v1/documents/" + j.remoteId(), 503, "UNAVAILABLE");
        for (int i = 0; i < 10; i++) assertThat(tickNow()).isZero();
        assertThat(row(j.id()).get("status")).isEqualTo("PROCESSING");
        assertThat(row(j.id()).get("failures")).isEqualTo(0);

        fake.clearFailures();
        fake.failWith("GET", "/v1/documents/" + j.remoteId(), 422, "BROKEN");
        for (int i = 0; i < 9; i++) assertThat(tickNow()).isZero();
        assertThat(row(j.id()).get("failures")).isEqualTo(9);
        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("status")).isEqualTo("FAILED");
        assertThat(row(j.id()).get("error_code")).isEqualTo("BROKEN");
        assertThat(deletesOf(j)).isEqualTo(1);
    }

    void assertTooLarge(Job j) {
        assertThat(tickNow()).isEqualTo(1);
        assertThat(row(j.id()).get("status")).isEqualTo("FAILED");
        assertThat(row(j.id()).get("error_code")).isEqualTo("OUTPUT_TOO_LARGE");
        assertThat(storage.listKeys(j.prefix())).isEmpty();
    }

    @Test
    void jsonOverTheCapFails() {
        Job j = submit(null);
        fake.setDocument(j.remoteId(), "ready", 1, "x".repeat(32 * MIB + 1), "# a", Map.of());
        assertTooLarge(j);
    }

    @Test
    void markdownOverTheCapFails() {
        Job j = submit(null);
        fake.setDocument(j.remoteId(), "ready", 1, "{}", "x".repeat(8 * MIB + 1), Map.of());
        assertTooLarge(j);
    }

    @Test
    void tooManyImagesFail() {
        Job j = submit(null);
        ready(j, images(501));
        assertTooLarge(j);
    }

    @Test
    void totalOverTheCapFails() {
        Job j = submit(null);
        byte[] big = new byte[16 * MIB];
        Map<String, byte[]> images = new LinkedHashMap<>();
        for (int i = 0; i < 12; i++) images.put(image(i), big);   // 192 MiB
        images.put(image(12), new byte[8 * MIB]);                  // + 8 MiB, and the json and md push it past 200
        ready(j, images);
        assertTooLarge(j);
    }

    @Test
    void over300ImagesAreCollected() {
        Job j = submit(null);
        ready(j, images(320));

        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("status")).isEqualTo("READY");
        assertThat(row(j.id()).get("image_count")).isEqualTo(320);
        assertThat(storage.listKeys(j.prefix() + "images/")).hasSize(320);
    }

    @Test
    void remoteDeleteFailureKeepsResult() {
        Job j = submit(null);
        ready(j, images(1));
        fake.failWith("DELETE", "/v1/documents/" + j.remoteId(), 500, "INTERNAL");

        assertThat(tickNow()).isEqualTo(1);

        assertThat(row(j.id()).get("status")).isEqualTo("READY");
        assertThat(row(j.id()).get("remote_deleted")).isEqualTo(false);
        assertThat(events.converted).hasSize(1);
    }

    @Test
    void twoCollectorsPublishOneEvent() throws Exception {
        Job j = submit(null);
        ready(j, images(3));
        jdbc.update("UPDATE media_document_job SET next_check_at = now()");
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Integer>> runs = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            runs.add(CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return collector.tick();
            }));
        }
        int puts = storage.streamPuts();
        start.countDown();

        assertThat(runs.get(0).get() + runs.get(1).get()).isEqualTo(1);
        assertThat(events.converted).hasSize(1);
        assertThat(storage.streamPuts() - puts).isEqualTo(5);
        assertThat(deletesOf(j)).isEqualTo(1);
    }

    @Test
    void deletedWhileCollectingLeavesNothing() {
        Job j = submit(null);
        ready(j, images(3));
        fake.onNextDocumentArtifact(() -> conversions.delete(j.id(), null));

        assertThat(tickNow()).isZero();

        assertThat(storage.listKeys(j.prefix())).isEmpty();
        assertThat(events.converted).isEmpty();
        assertThat(events.failed).isEmpty();
        assertThat(deletesOf(j)).isEqualTo(1);
    }

    @Test
    void aStorageOutageNeverThrowsAwayAFinishedConversion() {
        Job j = submit(null);
        ready(j, images(1));
        storage.failPuts(true);

        for (int i = 0; i < 12; i++) assertThat(tickNow()).isZero();
        assertThat(row(j.id()).get("status")).isEqualTo("PROCESSING");
        assertThat(row(j.id()).get("failures")).isEqualTo(0);
        assertThat(storage.listKeys(j.prefix())).isEmpty();
        assertThat(deletesOf(j)).isZero();

        storage.failPuts(false);
        assertThat(tickNow()).isEqualTo(1);
        assertThat(row(j.id()).get("status")).isEqualTo("READY");
    }

    @Test
    void interruptedSubmissionIsGivenUp() {
        Job j = submit(null);
        jdbc.update("UPDATE media_document_job SET status = 'SUBMITTING', next_check_at = NULL, created_at = now() - interval '16 minutes'");

        assertThat(collector.tick()).isEqualTo(1);

        assertThat(row(j.id()).get("error_code")).isEqualTo("SUBMIT_INTERRUPTED");
        assertThat(events.failed).hasSize(1);
        assertThat(fake.documentDeleted(j.remoteId())).isTrue();
    }

    @Test
    void cleanupRemovesOldTests() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("doccln");
        Job old = submit(null);
        Job recent = submit(null);
        Job tenant = submit(t.tenantId());
        ready(old, images(1));
        ready(recent, images(1));
        ready(tenant, images(1));
        tickNow();
        jdbc.update("UPDATE media_document_job SET created_at = now() - interval '7 days 1 minute' WHERE id IN (?, ?)",
                old.id(), tenant.id());

        collector.cleanup();

        assertThat(conversions.find(old.id(), null)).isEmpty();
        assertThat(storage.listKeys(old.prefix())).isEmpty();
        assertThat(conversions.find(recent.id(), null)).isPresent();
        assertThat(conversions.find(tenant.id(), t.tenantId())).isPresent();
        assertThat(storage.listKeys(tenant.prefix())).hasSize(3);
    }
}
