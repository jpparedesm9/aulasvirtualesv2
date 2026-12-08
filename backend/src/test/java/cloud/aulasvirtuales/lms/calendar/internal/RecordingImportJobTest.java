package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingStore.Row;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.RecordingStatus;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Importación de la grabación a la biblioteca (spec 2026-11-03 §5.3 a §5.5): la fila {@code IMPORTING} pasa a {@code READY} con su asset
 * y un aviso al docente, con reintentos, arrendamiento contra importaciones dobles y sondeo de lo que el webhook no entregó.
 * El almacenamiento es el de memoria; la descarga por URL (solo https) se sustituye por un doble de {@link RecordingSourceFallback}.
 */
@Import(RecordingImportJobTest.MemoryStorage.class)
class RecordingImportJobTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String INBOX = "inbox-bucket";
    static final String DOWNLOADS = "downloads";
    static final String CLIP = "clip.mp4";

    @Autowired RecordingService service;
    @Autowired RecordingImportQueue queue;
    @MockitoSpyBean RecordingStore recordings;
    @Autowired EventStore events;
    @Autowired Assets assets;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @Autowired MockMvcTester mvc;
    @Autowired ApplicationEventPublisher publisher;
    @MockitoBean Notifications notifications;
    @MockitoBean RecordingSourceFallback fallback;
    @MockitoSpyBean RecordingImportJob job;
    final FakeRealtimeKit rtk = FakeRealtimeKit.get();

    TestFixtures.ProvisionedTenant t;
    UUID rootId, eventId;

    @BeforeEach
    void seed() {
        rtk.reset();
        storage.copyFails(false);
        storage.copyUnsupported(false);
        storage.failDeletes(false);
        rootId = BunnyTestSettings.rootId(dataSource);
        configureRealtimeKit();
        t = fixtures.provision("recimp");
        // 2026-11-03T03:00Z son las 22:00 del día 2 en Guayaquil: el nombre del archivo lleva la fecha de la zona del evento
        eventId = as(() -> events.insert(new EventStore.Row(null, null, "Clase de Algebra", "", Instant.parse("2026-11-03T03:00:00Z"), 60,
                "America/Guayaquil", "ONLINE", "https://zoom.us/j/1", null, null, t.adminUserId(), null, null, 0, null, null, null, false,
                null, null, "REALTIMEKIT", null, null)));
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        if (t == null) return;
        superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void configureRealtimeKit() {
        settings.update(rootId, Map.of(
                SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef0123456789abcdef",
                SettingKeys.REALTIMEKIT_APP_ID, "11111111-2222-3333-4444-555555555555",
                SettingKeys.REALTIMEKIT_API_TOKEN, "cf-api-token-AAAAAAAA",
                SettingKeys.REALTIMEKIT_INBOX_BUCKET, INBOX,
                SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "inbox-access-key",
                SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "inbox-secret-key"));
    }

    // ---- ayudas ----

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            work.accept(new JdbcTemplate(ds));
        } finally {
            ds.destroy();
        }
    }

    private void touch(UUID id, String sqlInterval) {
        superuser(j -> j.update("UPDATE event_recording SET updated_at = now() + CAST(? AS interval) WHERE id = ?", sqlInterval, id));
    }

    private long assetCount() {
        long[] n = new long[1];
        superuser(j -> n[0] = j.queryForObject("SELECT count(*) FROM asset WHERE tenant_id = ?", Long.class, t.tenantId()));
        return n[0];
    }

    private String inboxKey(String file) { return t.tenantId() + "/" + eventId + "/" + file; }

    /** Fila {@code IMPORTING} como la deja el webhook, con su objeto ya en la bandeja si {@code inInbox}. */
    private UUID importing(boolean inInbox) {
        UUID rtkId = UUID.randomUUID();
        String key = inboxKey("clase_abc.mp4");
        if (inInbox) storage.putIn(INBOX, key, "application/octet-stream", new byte[] {1, 2, 3, 4});
        UUID id = as(() -> recordings.insert(new Row(null, eventId, rtkId, UUID.randomUUID(), null, "IMPORTING", null, null, key, 4L, 60, null, null,
                null, null, null)));
        recordingIds.put(id, rtkId);
        return id;
    }

    private final Map<UUID, UUID> recordingIds = new java.util.concurrent.ConcurrentHashMap<>();

    private Row row(UUID id) { return as(() -> recordings.find(id).orElseThrow()); }

    /** Un archivo ya descargado, que el doble de la descarga por URL entrega como asset. */
    private void stubDownload() {
        storage.putIn(DOWNLOADS, CLIP, "video/mp4", new byte[] {9, 8, 7});
        when(fallback.fetch(any(), any())).thenAnswer(inv -> assets.importFromBucket(DOWNLOADS, CLIP, inv.getArgument(1)));
    }

    private RecordingStatus uploadedWithUrl(UUID rtkId, Instant expiry) {
        return new RecordingStatus(rtkId, "UPLOADED", "clase_abc.mp4", 4L, 60, null, null, "https://r2.test/clase_abc.mp4?sig=secretsig", expiry);
    }

    private List<NotificationRequest> readyNotices() {
        var captor = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notifications, Mockito.atLeast(0)).publish(captor.capture());
        return captor.getAllValues().stream().filter(r -> "event.recording_ready".equals(r.type())).toList();
    }

    private static void awaitTrue(BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("no ocurrió a tiempo: " + what);
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    // ---- importación ----

    @Test
    void importMovesObjectAndNotifiesCreator() {
        UUID id = importing(true);

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.error()).isNull();
        assertThat(r.assetId()).isNotNull();
        AssetView asset = as(() -> assets.find(r.assetId()).orElseThrow());
        assertThat(asset.status()).isEqualTo("READY");
        assertThat(asset.purpose()).isEqualTo("COURSE_VIDEO");
        assertThat(asset.visibility()).isEqualTo("PRIVATE");
        assertThat(asset.ownerUserId()).isEqualTo(t.adminUserId());
        assertThat(asset.contentType()).isEqualTo("video/mp4");
        assertThat(asset.originalFilename()).isEqualTo("Clase_de_Algebra-2026-11-02.mp4");
        assertThat(storage.existsIn(INBOX, inboxKey("clase_abc.mp4"))).as("la bandeja queda vacía").isFalse();
        List<NotificationRequest> notices = readyNotices();
        assertThat(notices).hasSize(1);
        assertThat(notices.getFirst().recipients()).containsExactly(t.adminUserId());
        assertThat(notices.getFirst().link()).isEqualTo("/calendar?evento=" + eventId);
        assertThat(notices.getFirst().params().getFirst()).isEqualTo("Clase de Algebra");
        assertThat(rtk.requests()).as("con el objeto en la bandeja no se toca la API").isEmpty();
    }

    @Test
    void inAReadOnlyCourseTheRecordingIsNotPublishedAloneAndReopeningLetsPublishItByHand() {
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"RI1\",\"fullName\":\"Importar 1\"}"), "$.id");
        UUID unit = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Unidad 1\"}"), "$.id"));
        UUID courseEvent = as(() -> events.insert(new EventStore.Row(null, UUID.fromString(courseId), "Clase final", "", Instant.parse("2026-11-03T03:00:00Z"),
                60, "America/Guayaquil", "ONLINE", "https://zoom.us/j/1", null, null, t.adminUserId(), null, null, 0, null, null, null, false,
                null, null, unit, "REALTIMEKIT", null, null)));
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        String key = t.tenantId() + "/" + courseEvent + "/clase_abc.mp4";
        storage.putIn(INBOX, key, "application/octet-stream", new byte[] {1, 2, 3, 4});
        UUID id = as(() -> recordings.insert(new Row(null, courseEvent, UUID.randomUUID(), UUID.randomUUID(), null, "IMPORTING", null, null, key, 4L, 60,
                null, null, null, null, null)));

        job.run(t.tenantId(), id);

        // la importación termina, pero la publicación sola la rechaza el curso cerrado: queda READY, con asset y sin ítem
        Row ready = row(id);
        assertThat(ready.status()).isEqualTo("READY");
        assertThat(ready.assetId()).isNotNull();
        assertThat(ready.publishedItemId()).isNull();
        assertThat(api.post(admin, "/api/tenant/events/" + courseEvent + "/recordings/" + id + "/publish", "{\"title\":\"Clase final\"}"))
                .hasStatus(409);

        // reabierto el periodo, la publicación a mano crea el ítem
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        var published = api.post(admin, "/api/tenant/events/" + courseEvent + "/recordings/" + id + "/publish", "{\"title\":\"Clase final\"}");
        assertThat(published).hasStatus(201);
        assertThat(row(id).publishedItemId()).isEqualTo(UUID.fromString(TenantApi.json(published, "$.itemId")));
    }

    @Test
    void importIsIdempotent() {
        UUID id = importing(true);

        job.run(t.tenantId(), id);
        job.run(t.tenantId(), id);

        assertThat(row(id).status()).isEqualTo("READY");
        assertThat(assetCount()).isEqualTo(1);
        assertThat(readyNotices()).hasSize(1);
    }

    @Test
    void importIsExclusiveUnderConcurrency() throws Exception {
        UUID id = importing(false);
        rtk.setRecording(recordingIds.get(id), uploadedWithUrl(recordingIds.get(id), Instant.now().plus(Duration.ofHours(1))));
        storage.putIn(DOWNLOADS, CLIP, "video/mp4", new byte[] {9, 8, 7});
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger fetches = new AtomicInteger();
        when(fallback.fetch(any(), any())).thenAnswer(inv -> {
            fetches.incrementAndGet();
            entered.countDown();
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            return assets.importFromBucket(DOWNLOADS, CLIP, inv.getArgument(1));
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<Void> first = CompletableFuture.runAsync(() -> job.run(t.tenantId(), id), pool);
            assertThat(entered.await(30, TimeUnit.SECONDS)).as("el primero está dentro de la importación").isTrue();

            job.run(t.tenantId(), id);   // arrendamiento vigente: este vuelve al instante sin importar nada

            assertThat(fetches.get()).isEqualTo(1);
            assertThat(row(id).status()).isEqualTo("IMPORTING");
            release.countDown();
            first.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(row(id).status()).isEqualTo("READY");
        assertThat(assetCount()).isEqualTo(1);
        assertThat(readyNotices()).hasSize(1);
    }

    @Test
    void simultaneousRunsImportOnce() throws Exception {
        UUID id = importing(true);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<CompletableFuture<Void>> runs = List.of(
                    CompletableFuture.runAsync(() -> { await(start); job.run(t.tenantId(), id); }, pool),
                    CompletableFuture.runAsync(() -> { await(start); job.run(t.tenantId(), id); }, pool));
            start.countDown();
            for (var f : runs) f.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(row(id).status()).isEqualTo("READY");
        assertThat(assetCount()).isEqualTo(1);
        assertThat(readyNotices()).hasSize(1);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void missingInboxObjectFallsBackToDownloadUrl() {
        UUID id = importing(false);
        rtk.setRecording(recordingIds.get(id), uploadedWithUrl(recordingIds.get(id), Instant.now().plus(Duration.ofHours(1))));
        stubDownload();

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.assetId()).isNotNull();
        var uri = ArgumentCaptor.forClass(URI.class);
        var req = ArgumentCaptor.forClass(ImportRequest.class);
        verify(fallback).fetch(uri.capture(), req.capture());
        assertThat(uri.getValue().getHost()).isEqualTo("r2.test");
        assertThat(req.getValue().filename()).isEqualTo("Clase de Algebra-2026-11-02.mp4");
        assertThat(req.getValue().contentType()).isEqualTo("video/mp4");
        assertThat(req.getValue().ownerUserId()).isEqualTo(t.adminUserId());
        assertThat(rtk.requests()).anyMatch(q -> q.method().equals("GET") && q.path().endsWith("/recordings/" + recordingIds.get(id)));
        assertThat(readyNotices()).hasSize(1);
    }

    @Test
    void expiredDownloadUrlFails() {
        UUID expired = importing(false);
        rtk.setRecording(recordingIds.get(expired), uploadedWithUrl(recordingIds.get(expired), Instant.now().minus(Duration.ofMinutes(1))));
        UUID noUrl = importing(false);
        rtk.setRecording(recordingIds.get(noUrl), new RecordingStatus(recordingIds.get(noUrl), "UPLOADED", "clase_abc.mp4", 4L, 60, null, null, null, null));

        job.run(t.tenantId(), expired);
        job.run(t.tenantId(), noUrl);

        assertThat(row(expired).status()).isEqualTo("FAILED");
        assertThat(row(expired).error()).isEqualTo("download-expired");
        assertThat(row(noUrl).status()).isEqualTo("FAILED");
        assertThat(row(noUrl).error()).isEqualTo("download-expired");
        verify(fallback, never()).fetch(any(), any());
        assertThat(readyNotices()).isEmpty();
    }

    @Test
    void tenRetriesThenFailed() {
        UUID id = importing(false);   // bandeja vacía y la API responde 500 cada vez
        for (int n = 1; n <= 9; n++) {
            rtk.failNextWith(500);
            job.run(t.tenantId(), id);
            Row r = row(id);
            assertThat(r.status()).as("intento %d", n).isEqualTo("IMPORTING");
            assertThat(r.error()).isEqualTo("download-failed#" + n);
        }
        rtk.failNextWith(500);
        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.error()).isEqualTo("download-failed");
        assertThat(readyNotices()).isEmpty();
        assertThat(assetCount()).isZero();
    }

    @Test
    void rerunAfterAttachedAssetSkipsImport() {
        UUID id = importing(false);
        storage.putIn(DOWNLOADS, CLIP, "video/mp4", new byte[] {9, 8, 7});
        AssetView existing = as(() -> assets.importFromBucket(DOWNLOADS, CLIP,
                new ImportRequest("previa.mp4", "video/mp4", cloud.aulasvirtuales.lms.storage.AssetPurpose.COURSE_VIDEO,
                        cloud.aulasvirtuales.lms.storage.UploadRequest.Visibility.PRIVATE, t.adminUserId())));
        assertThat(as(() -> recordings.attachAsset(id, existing.id()))).isTrue();
        assertThat(row(id).status()).as("attachAsset no cambia el estado").isEqualTo("IMPORTING");

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.assetId()).isEqualTo(existing.id());
        assertThat(assetCount()).as("no se importó otro").isEqualTo(1);
        assertThat(rtk.requests()).isEmpty();
        verify(fallback, never()).fetch(any(), any());
        assertThat(readyNotices()).hasSize(1);
    }

    @Test
    void withoutInboxARowThatHasAnInboxKeyGoesStraightToTheDownloadUrl() {
        settings.clear(rootId, SettingKeys.REALTIMEKIT_INBOX_BUCKET);   // the stored keys stay: a blank bucket means no inbox
        UUID id = importing(true);                                      // the row carries an inbox key and the object is even there
        rtk.setRecording(recordingIds.get(id), uploadedWithUrl(recordingIds.get(id), Instant.now().plus(Duration.ofHours(1))));
        stubDownload();

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.assetId()).isNotNull();
        verify(fallback).fetch(any(), any());
        assertThat(readyNotices()).hasSize(1);
    }

    @Test
    void withInboxTheBehaviourIsUnchanged() {
        UUID id = importing(true);

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("READY");
        verify(fallback, never()).fetch(any(), any());
    }

    @Test
    void storageErrorDoesNotFallBackToDownload() {
        UUID id = importing(true);
        rtk.setRecording(recordingIds.get(id), uploadedWithUrl(recordingIds.get(id), Instant.now().plus(Duration.ofHours(1))));
        storage.copyFails(true);   // un fallo de almacenamiento que no es «el objeto no existe» (p. ej. un 403 en el origen)

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("IMPORTING");
        assertThat(r.error()).isEqualTo("inbox-error#1");
        verify(fallback, never()).fetch(any(), any());
        assertThat(rtk.requests()).isEmpty();
        assertThat(readyNotices()).isEmpty();
    }

    @Test
    void failedAttemptReleasesTheLeaseButHidesTheRowFromTheSweepForAWhile() {
        UUID id = importing(true);
        storage.copyFails(true);
        job.run(t.tenantId(), id);
        assertThat(row(id).error()).isEqualTo("inbox-error#1");

        storage.copyFails(false);
        service.sweep(Instant.now());   // recién fallada: el sondeo la deja para más tarde
        assertThat(row(id).status()).isEqualTo("IMPORTING");

        job.run(t.tenantId(), id);      // pero un reintento directo sí puede reclamarla: no hay arrendamiento
        assertThat(row(id).status()).isEqualTo("READY");
    }

    // ---- sondeo ----

    @Test
    void sweepPollsStaleRecordings() {
        UUID rtkId = UUID.randomUUID();
        UUID meeting = UUID.randomUUID();
        as(() -> events.setMeeting(eventId, meeting));
        UUID id = as(() -> recordings.insert(new Row(null, eventId, rtkId, meeting, null, "UPLOADING", null, null, null, null, null, null, null,
                null, null, null)));
        touch(id, "-1 hour");
        storage.putIn(INBOX, inboxKey("clase_sondeo.mp4"), "application/octet-stream", new byte[] {5, 5, 5});
        rtk.setRecording(rtkId, new RecordingStatus(rtkId, "UPLOADED", "clase_sondeo.mp4", 3L, 120, Instant.parse("2026-11-03T03:00:05Z"),
                Instant.parse("2026-11-03T04:00:04Z"), null, null));

        as(() -> { service.sweep(Instant.now()); return null; });

        awaitTrue(() -> "READY".equals(row(id).status()), "la grabación sondeada llega a READY");
        Row r = row(id);
        assertThat(r.inboxKey()).isEqualTo(inboxKey("clase_sondeo.mp4"));
        assertThat(r.durationSeconds()).isEqualTo(120);
        assertThat(assetCount()).isEqualTo(1);
        assertThat(readyNotices()).hasSize(1);
        assertThat(storage.existsIn(INBOX, inboxKey("clase_sondeo.mp4"))).isFalse();
    }

    @Test
    void sweepLeavesFreshRecordingsAndFailsOnesMissingForAWeek() {
        UUID meeting = UUID.randomUUID();
        as(() -> events.setMeeting(eventId, meeting));
        UUID fresh = as(() -> recordings.insert(new Row(null, eventId, UUID.randomUUID(), meeting, null, "RECORDING", null, null, null, null, null,
                null, null, null, null, null)));
        UUID missing = as(() -> recordings.insert(new Row(null, eventId, UUID.randomUUID(), meeting, null, "UPLOADING", null, null, null, null, null,
                null, null, null, null, null)));
        UUID young = as(() -> recordings.insert(new Row(null, eventId, UUID.randomUUID(), meeting, null, "UPLOADING", null, null, null, null, null,
                null, null, null, null, null)));
        touch(missing, "-2 hours");
        touch(young, "-2 hours");
        superuser(j -> j.update("UPDATE event_recording SET created_at = now() - interval '8 days' WHERE id = ?", missing));

        as(() -> { service.sweep(Instant.now()); return null; });

        assertThat(row(fresh).status()).isEqualTo("RECORDING");
        assertThat(row(young).status()).as("ausente en la API pero de hace menos de 7 días: se espera").isEqualTo("UPLOADING");
        assertThat(row(missing).status()).isEqualTo("FAILED");
        assertThat(row(missing).error()).isEqualTo("rtk-missing");
        assertThat(rtk.requests()).as("solo se consultaron las dos viejas").hasSize(2);
    }

    @Test
    void freshLeaseIsSkippedBySweep() {
        UUID leased = importing(true), justArrived = importing(true), expired = importing(true);
        touch(leased, "30 minutes");        // arrendada por otra ejecución
        touch(justArrived, "-1 minute");    // el aviso acaba de llegar: su oyente la importará
        touch(expired, "-6 minutes");       // nadie la tomó en más de 5 min
        Instant leasedBefore = row(leased).updatedAt(), arrivedBefore = row(justArrived).updatedAt();

        as(() -> { service.sweep(Instant.now()); return null; });

        awaitTrue(() -> "READY".equals(row(expired).status()), "la de arrendamiento vencido se importa");
        awaitTrue(() -> queue.inFlight() == 0, "el ejecutor queda ocioso: nada encolado de más sigue en vuelo");
        assertThat(row(leased).status()).isEqualTo("IMPORTING");
        assertThat(row(justArrived).status()).isEqualTo("IMPORTING");
        assertThat(row(leased).updatedAt()).as("la arrendada no se reclamó").isEqualTo(leasedBefore);
        assertThat(row(justArrived).updatedAt()).as("la recién llegada no se reclamó").isEqualTo(arrivedBefore);
        assertThat(assetCount()).as("solo la de arrendamiento vencido se importó").isEqualTo(1);
        job.run(t.tenantId(), leased);
        assertThat(row(leased).status()).as("tampoco un run directo toma una fila arrendada").isEqualTo("IMPORTING");
        assertThat(assetCount()).isEqualTo(1);
    }

    @Test
    void notificationFailureKeepsTheRecordingReady() {
        UUID id = importing(true);
        doThrow(new IllegalStateException("campana caída")).when(notifications).publish(any());

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).as("el aviso es de cortesía: READY se confirma igualmente").isEqualTo("READY");
        assertThat(r.assetId()).isNotNull();
        assertThat(assetCount()).isEqualTo(1);
    }

    // ---- el asset de esta ejecución no queda huérfano si la fila ya no es nuestra ----

    /** Sirve el vídeo descargado {@code key} como asset; con {@code afterImport} se simula lo que ocurre justo antes de guardarlo en la fila. */
    private void stubDownloadOf(String key, Runnable afterImport) {
        storage.putIn(DOWNLOADS, key, "video/mp4", new byte[] {9, 8, 7});
        when(fallback.fetch(any(), any())).thenAnswer(inv -> {
            AssetView view = assets.importFromBucket(DOWNLOADS, key, inv.getArgument(1));
            afterImport.run();
            return view;
        });
    }

    private UUID importingFromApi() {
        UUID id = importing(false);
        rtk.setRecording(recordingIds.get(id), uploadedWithUrl(recordingIds.get(id), Instant.now().plus(Duration.ofHours(1))));
        return id;
    }

    @Test
    void eventDeletedWhileImportingDoesNotLeaveAnOrphanAsset() {
        UUID id = importingFromApi();
        int objectsBefore = storage.count();
        // el evento (y con él la fila de la grabación, por cascada) desaparece justo antes de que el asset se guarde en ella
        stubDownloadOf("evento-borrado.mp4", () -> superuser(j -> j.update("DELETE FROM event WHERE id = ?", eventId)));

        job.run(t.tenantId(), id);

        assertThat(as(() -> recordings.find(id))).as("la fila cayó con el evento").isEmpty();
        assertThat(assetCount()).as("el asset recién importado no queda en la base").isZero();
        assertThat(storage.count()).as("ni el objeto en el almacenamiento").isEqualTo(objectsBefore);
        assertThat(readyNotices()).isEmpty();
    }

    @Test
    void supersededImporterDeletesItsOwnAsset() throws Exception {
        UUID id = importingFromApi();
        int objectsBefore = storage.count();
        storage.putIn(DOWNLOADS, "primero.mp4", "video/mp4", new byte[] {1, 1, 1});
        storage.putIn(DOWNLOADS, "segundo.mp4", "video/mp4", new byte[] {2, 2, 2});
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        when(fallback.fetch(any(), any())).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {   // la primera ejecución se queda dentro hasta que la otra termine
                entered.countDown();
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                return assets.importFromBucket(DOWNLOADS, "primero.mp4", inv.getArgument(1));
            }
            return assets.importFromBucket(DOWNLOADS, "segundo.mp4", inv.getArgument(1));
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<Void> first = CompletableFuture.runAsync(() -> job.run(t.tenantId(), id), pool);
            assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
            touch(id, "-1 minute");   // el arrendamiento de la primera venció (cayó, o tardó más que él): otra ejecución toma la fila

            job.run(t.tenantId(), id);
            Row winner = row(id);
            assertThat(winner.status()).isEqualTo("READY");
            assertThat(assetCount()).isEqualTo(1);

            release.countDown();
            first.get(30, TimeUnit.SECONDS);
            assertThat(row(id).assetId()).as("la ganadora conserva el suyo").isEqualTo(winner.assetId());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(assetCount()).as("el de la perdedora se borró").isEqualTo(1);
        assertThat(storage.count()).isEqualTo(objectsBefore + 1);
        assertThat(as(() -> assets.find(row(id).assetId()))).isPresent();
        assertThat(readyNotices()).hasSize(1);
    }

    @Test
    void assetOfARowGoneBetweenAttachAndReadyIsDeleted() {
        UUID id = importing(true);
        int objectsBefore = storage.count();
        // el espía corre dentro de la transacción de cada llamada: se actúa justo ANTES de `ready`, cuando aún no ha bloqueado nada
        doAnswer(inv -> {
            superuser(j -> j.update("DELETE FROM event_recording WHERE id = ?", id));
            return inv.callRealMethod();
        }).when(recordings).ready(any(), any());

        job.run(t.tenantId(), id);

        assertThat(assetCount()).isZero();
        assertThat(storage.count()).isEqualTo(objectsBefore);
        assertThat(readyNotices()).isEmpty();
    }

    @Test
    void assetTheRowAlreadyReferencesIsNeverDeletedWhenReadyReturnsFalse() {
        UUID id = importing(true);
        // otra ejecución tomó la fila tras guardar nuestro asset y la dejó READY con ese mismo asset
        doAnswer(inv -> {
            superuser(j -> j.update("UPDATE event_recording SET status = 'READY' WHERE id = ?", id));
            return inv.callRealMethod();
        }).when(recordings).ready(any(), any());

        job.run(t.tenantId(), id);

        Row r = row(id);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.assetId()).isNotNull();
        assertThat(as(() -> assets.find(r.assetId()))).as("el asset respalda la fila: no se toca").isPresent();
        assertThat(assetCount()).isEqualTo(1);
    }

    @Test
    void unexpectedFailureCountsAnAttemptAndEndsFailed() {
        UUID id = importing(true);
        superuser(j -> j.update("UPDATE event SET timezone = 'No/Existe' WHERE id = ?", eventId));   // el nombre del archivo no se puede componer

        job.run(t.tenantId(), id);
        Row first = row(id);
        assertThat(first.status()).isEqualTo("IMPORTING");
        assertThat(first.error()).isEqualTo("import-failed#1");
        assertThat(first.updatedAt()).as("el arrendamiento se libera").isBeforeOrEqualTo(Instant.now().plusSeconds(1));

        for (int n = 2; n <= 10; n++) job.run(t.tenantId(), id);

        assertThat(row(id).status()).isEqualTo("FAILED");
        assertThat(row(id).error()).isEqualTo("import-failed");
    }

    @Test
    void missingInboxKeyGoesStraightToTheApi() {
        UUID rtkId = UUID.randomUUID();
        UUID id = as(() -> recordings.insert(new Row(null, eventId, rtkId, UUID.randomUUID(), null, "IMPORTING", null, null, null, null, null, null,
                null, null, null, null)));
        rtk.setRecording(rtkId, uploadedWithUrl(rtkId, Instant.now().plus(Duration.ofHours(1))));
        stubDownload();

        job.run(t.tenantId(), id);

        assertThat(row(id).status()).isEqualTo("READY");
        assertThat(row(id).error()).isNull();
        verify(fallback).fetch(any(), any());
    }

    @Test
    void sweepClearsStaleLive() {
        UUID m1 = UUID.randomUUID(), m2 = UUID.randomUUID();
        UUID stale = as(() -> events.insert(eventRow("Vieja", 60)));
        UUID running = as(() -> events.insert(eventRow("En curso", 60)));
        as(() -> { events.setMeeting(stale, m1); events.setMeeting(running, m2); return null; });
        Instant now = Instant.now();
        // 60 min de clase + 2 h de margen = 3 h: hace 4 h está vencida, hace 2 h sigue en curso
        as(() -> { events.setLive(m1, now.minus(Duration.ofHours(4))); events.setLive(m2, now.minus(Duration.ofHours(2))); return null; });

        as(() -> { service.sweep(now); return null; });

        assertThat(as(() -> events.find(stale).orElseThrow().meetingLiveSince())).isNull();
        assertThat(as(() -> events.find(running).orElseThrow().meetingLiveSince())).isNotNull();
    }

    @Test
    void notConfiguredSkipsApiButStillClearsLive() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        UUID meeting = UUID.randomUUID(), liveMeeting = UUID.randomUUID();
        UUID polled = as(() -> recordings.insert(new Row(null, eventId, UUID.randomUUID(), meeting, null, "UPLOADING", null, null, null, null, null,
                null, null, null, null, null)));
        touch(polled, "-2 hours");
        UUID imp = importing(true);
        touch(imp, "-10 minutes");
        UUID live = as(() -> events.insert(eventRow("Colgada", 30)));
        Instant now = Instant.now();
        as(() -> { events.setMeeting(live, liveMeeting); events.setLive(liveMeeting, now.minus(Duration.ofHours(5))); return null; });

        as(() -> { service.sweep(now); return null; });

        assertThat(rtk.requests()).isEmpty();
        assertThat(row(polled).status()).isEqualTo("UPLOADING");
        assertThat(row(imp).status()).isEqualTo("IMPORTING");
        assertThat(as(() -> events.find(live).orElseThrow().meetingLiveSince())).isNull();
    }

    // ---- oyente ----

    @Test
    void listenerOnlySubmitsToExecutor() throws Exception {
        UUID id = importing(true);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<String> thread = new AtomicReference<>();
        doAnswer(inv -> {
            thread.set(Thread.currentThread().getName());
            started.countDown();
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            return inv.callRealMethod();
        }).when(job).run(any(), any());
        String caller = Thread.currentThread().getName();

        publisher.publishEvent(new RecordingImportRequested(t.tenantId(), id));   // vuelve sin esperar a la importación

        assertThat(started.await(30, TimeUnit.SECONDS)).isTrue();
        assertThat(row(id).status()).as("el oyente no importó en la hebra que publica").isEqualTo("IMPORTING");
        assertThat(thread.get()).startsWith("calendar-import-").isNotEqualTo(caller);
        release.countDown();
        awaitTrue(() -> "READY".equals(row(id).status()), "la importación termina en la hebra del ejecutor");
        verify(job, times(1)).run(t.tenantId(), id);
    }

    private EventStore.Row eventRow(String title, int minutes) {
        return new EventStore.Row(null, null, title, "", Instant.parse("2026-11-03T15:00:00Z"), minutes, "UTC", "ONLINE", "https://zoom.us/j/1",
                null, null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, "REALTIMEKIT", null, null);
    }
}
