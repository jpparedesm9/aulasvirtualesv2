package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.RecordingStore.Row;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.RecordingStatus;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: RecordingImportJob
 * Imports a meeting's recording into the library (spec 2026-11-03 section 5.3): moves the file from the RealtimeKit inbox (or, without an
 * inbox, from the API download URL) into a private {@code COURSE_VIDEO} asset of the teacher who created the event, and notifies them. It runs
 * on the {@code calendar-import-*} thread (listener of {@link RecordingImportRequested}) or from the sweep; it never throws.
 *
 * <p><b>One importer per row.</b> No lock is held during the work (a download can last 30 min): a short transaction locks the row
 * ({@code FOR UPDATE SKIP LOCKED}), <i>leases</i> it by setting {@code updated_at} 45 min in the future and closes; the work runs outside
 * any transaction. A row with {@code updated_at <= now()} is free (just created by the webhook, or released by a failed attempt); a leased
 * one is skipped by any other {@code run}. If the process dies, the row becomes eligible for the sweep ~50 min after being leased (45 of
 * lease + 5 of rest) and, with the 15 min tick, up to ~65 min: that holds only for an importer crash. A recorded failed attempt releases
 * the lease and is retried in about 5-20 min (5 min rest + tick).
 *
 * <p><b>Idempotency.</b> As soon as the asset exists its id is saved on the row ({@link RecordingStore#attachAsset}) and only then does it
 * become {@code READY}: if it dies in between, the retry sees the asset and skips the import. The window between creating the asset and saving
 * its id (two writes in different systems) cannot be closed: a failure right there leaves an orphan asset and the retry imports another;
 * this is accepted, since the source was already deleted and the case is extremely rare. If, when saving the id or moving to {@code READY},
 * the row is no longer this run's (the event was deleted during the import, or a second importer finished first after the lease expired),
 * the asset it created is deleted ({@link #discard}); the one the row already references never is.
 *
 * <p><b>Errors.</b> The reason is stored as {@code <code>#<n>} with n = failed attempts; at the tenth the row becomes {@code FAILED} with
 * the bare code. Any unexpected exit after the lease (any exception) counts as {@code import-failed}; an event that no longer exists leaves
 * {@code FAILED event-missing} at once. The notice to the teacher is a courtesy: if it fails, the recording stays {@code READY} anyway.
 * Codes: {@code inbox-error} (a storage failure that is not "the object does not exist": it is not downloaded by URL, a 403 or a network
 * outage must be seen), {@code import-failed}, {@code download-failed}, and {@code download-expired} (no valid URL: {@code FAILED} at once,
 * not retried). A row without an inbox key, or with RealtimeKit configured without an inbox bucket, goes straight to the API download. Only
 * the exception class and the recording id are logged, never a URL.
 */
@Component
class RecordingImportJob {
    private static final Logger log = LoggerFactory.getLogger(RecordingImportJob.class);
    static final int MAX_ATTEMPTS = 10;
    /** Longer than the URL download deadline (30 min) plus the copy: a lease cannot expire while the work is running. */
    static final Duration LEASE = Duration.ofMinutes(45);
    private static final int MAX_TITLE = 100;

    private final RecordingStore recordings; private final EventStore events; private final Assets assets; private final RealtimeKitClient client;
    private final RealtimeKitConfigProvider config; private final RecordingSourceFallback fallback; private final EventNotifier notifier;
    private final CalendarClock clock; private final TransactionTemplate tx, isolated; private final Materials materials;

    RecordingImportJob(RecordingStore recordings, EventStore events, Assets assets, RealtimeKitClient client, RealtimeKitConfigProvider config,
                       RecordingSourceFallback fallback, EventNotifier notifier, CalendarClock clock, PlatformTransactionManager txm, Materials materials) {
        this.materials = materials;
        this.recordings = recordings; this.events = events; this.assets = assets; this.client = client; this.config = config;
        this.fallback = fallback; this.notifier = notifier; this.clock = clock; this.tx = new TransactionTemplate(txm);
        this.isolated = new TransactionTemplate(txm);
        this.isolated.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void run(UUID tenantId, UUID recordingId) {
        try {
            TenantContext.runAs(tenantId, () -> work(recordingId));
        } catch (RuntimeException e) {
            log.warn("Importación de la grabación {} interrumpida ({})", recordingId, e.getClass().getSimpleName());
        }
    }

    private void work(UUID id) {
        RealtimeKitConfig cfg = config.current();
        if (!cfg.isConfigured()) {
            log.info("RealtimeKit sin configurar: la grabación {} espera", id);
            return;
        }
        Row row = tx.execute(s -> claim(id));
        if (row == null) return;
        try {
            process(cfg, row);
        } catch (RuntimeException e) {
            // any unexpected exit after the lease counts as an attempt: it releases the row and, at the tenth, leaves it FAILED
            attempt(row, "import-failed", e);
        }
    }

    private void process(RealtimeKitConfig cfg, Row row) {
        EventStore.Row event = events.find(row.eventId()).orElse(null);
        if (event == null) {
            log.warn("La grabación {} ya no tiene evento", row.id());
            tx.executeWithoutResult(s -> recordings.fail(row.id(), "event-missing"));
            return;
        }
        boolean created = row.assetId() == null;   // created by THIS run? only that asset is ours to delete
        UUID assetId = created ? importAsset(cfg, row, event) : row.assetId();
        if (assetId == null) return;   // the failure was already recorded, or the row is no longer ours and the asset was discarded
        Boolean ready = tx.execute(s -> recordings.ready(row.id(), assetId));
        if (!Boolean.TRUE.equals(ready)) {
            if (created) discard(row.id(), assetId, "la fila ya no estaba pendiente de importar");
            return;
        }
        // the notice is a courtesy and is separate: if it fails, the recording is already READY and is not reverted
        try {
            tx.executeWithoutResult(s -> notifier.recordingReady(event));
        } catch (RuntimeException e) {
            log.warn("Aviso de grabación lista no publicado para {} ({})", row.id(), e.getClass().getSimpleName());
        }
        autoPublish(row, event, assetId);
    }

    private Row claim(UUID id) {
        Optional<Row> locked = recordings.lockImporting(id);
        return locked.isPresent() && recordings.lease(id, LEASE) ? locked.get() : null;
    }

    /** The id of the asset already saved on the row, or {@code null} if it failed (recorded). */
    private UUID importAsset(RealtimeKitConfig cfg, Row row, EventStore.Row event) {
        ImportRequest request = new ImportRequest(fileName(event), "video/mp4", AssetPurpose.COURSE_VIDEO, UploadRequest.Visibility.PRIVATE,
                event.createdBy());
        AssetView view = null;
        // without an inbox configured, or without an inbox key on the row, there is nothing to look at there: straight to the API download
        if (cfg.hasInbox() && row.inboxKey() != null && !row.inboxKey().isBlank()) {
            try {
                view = assets.importFromBucket(cfg.inboxBucket(), row.inboxKey(), cfg.inboxAccessKey(), cfg.inboxSecretKey(), request);
            } catch (DomainException e) {
                if (e.code() != ErrorCode.NOT_FOUND) {
                    attempt(row, "import-failed", e);
                    return null;
                }
            } catch (RuntimeException e) {
                attempt(row, "inbox-error", e);
                return null;
            }
        }
        if (view == null) {
            view = download(cfg, row, request);   // the object is not in the inbox: the authenticated API gives a signed URL
            if (view == null) return null;
        }
        UUID assetId = view.id();
        if (!Boolean.TRUE.equals(tx.execute(s -> recordings.attachAsset(row.id(), assetId)))) {
            // the row vanished (event deleted during the import) or another importer superseded it: nobody references the asset just created
            discard(row.id(), assetId, "la fila cambió mientras se importaba");
            return null;
        }
        return assetId;
    }

    /**
     * Publishes the READY recording by itself in the event's unit (visible to students), if the event has a course and unit. It is a courtesy
     * and separate, like the notice: a failure (video quota full, unit deleted...) is logged and the recording stays READY to publish by hand.
     */
    private void autoPublish(Row row, EventStore.Row event, UUID assetId) {
        if (event.courseId() == null || event.sectionId() == null) return;
        try {
            long size = row.sizeBytes() != null ? row.sizeBytes() : assets.find(assetId).map(AssetView::sizeBytes).orElse(0L);
            String title = event.title().length() > MAX_TITLE ? event.title().substring(0, MAX_TITLE).trim() : event.title();
            UUID itemId = materials.publishRecordingAsSystem(event.courseId(), event.sectionId(), assetId, title, size, row.durationSeconds(), event.createdBy());
            tx.executeWithoutResult(s -> recordings.setPublished(row.id(), itemId));
            log.info("Grabación {} publicada sola en la unidad del evento {}", row.id(), event.id());
        } catch (RuntimeException e) {
            log.warn("Grabación {} no se publicó sola ({}): queda lista para publicar a mano", row.id(), e.getClass().getSimpleName());
        }
    }

    /**
     * Deletes the asset this run just created and the row has not adopted: without this it would stay orphaned forever (in {@code asset} and in
     * object storage; no sweep covers a ready {@code COURSE_VIDEO}). It runs in its own transaction and never throws: if some day the asset
     * already backs a published video, the delete fails on the FK and is only logged. If the row exists and already references that asset
     * (another importer adopted it in between) it is left alone. Only the exception class and the ids are logged, never a URL.
     */
    private void discard(UUID recordingId, UUID assetId, String reason) {
        try {
            Row current = recordings.find(recordingId).orElse(null);
            if (current != null && assetId.equals(current.assetId())) return;
            isolated.executeWithoutResult(s -> assets.delete(assetId));
            log.warn("Grabación {}: {}; se borró el asset {} recién importado", recordingId, reason, assetId);
        } catch (RuntimeException e) {
            log.warn("Grabación {}: {}; no se pudo borrar el asset {} recién importado ({})", recordingId, reason, assetId, e.getClass().getSimpleName());
        }
    }

    /** The download URL comes ONLY from the authenticated API, never from the webhook notice, and is written to no log. */
    private AssetView download(RealtimeKitConfig cfg, Row row, ImportRequest request) {
        Optional<RecordingStatus> status;
        try {
            status = client.recording(cfg, row.rtkRecordingId());
        } catch (RuntimeException e) {
            attempt(row, "download-failed", e);
            return null;
        }
        if (status.isEmpty()) {
            attempt(row, "download-failed", null);
            return null;
        }
        String url = status.get().downloadUrl();
        Instant expiry = status.get().downloadUrlExpiry();
        if (url == null || url.isBlank() || (expiry != null && !expiry.isAfter(clock.now()))) {
            log.warn("La grabación {} no tiene una URL de descarga vigente", row.id());
            tx.executeWithoutResult(s -> recordings.fail(row.id(), "download-expired"));
            return null;
        }
        try {
            return fallback.fetch(URI.create(url), request);
        } catch (RuntimeException e) {
            attempt(row, "download-failed", e);
            return null;
        }
    }

    private void attempt(Row row, String code, Throwable cause) {
        int n = attempts(row.error()) + 1;
        log.warn("Importación de la grabación {} fallida: {} #{}{}", row.id(), code, n, cause == null ? "" : " (" + cause.getClass().getSimpleName() + ")");
        tx.executeWithoutResult(s -> {
            if (n >= MAX_ATTEMPTS) recordings.fail(row.id(), code);
            else recordings.recordAttempt(row.id(), code + "#" + n);
        });
    }

    static int attempts(String error) {
        if (error == null) return 0;
        int i = error.lastIndexOf('#');
        if (i < 0) return 0;
        try {
            return Math.max(0, Integer.parseInt(error.substring(i + 1)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** {@code <title>-<yyyy-MM-dd>.mp4}, with the date in the event's zone. Assets finishes sanitizing the name. */
    static String fileName(EventStore.Row e) {
        String title = e.title().replaceAll("[\\p{Cntrl}/\\\\]", " ").replaceAll("\\s+", " ").trim();
        if (title.length() > MAX_TITLE) title = title.substring(0, MAX_TITLE).trim();
        if (title.isEmpty()) title = "Grabación";
        return title + "-" + e.startsAt().atZone(ZoneId.of(e.timezone())).toLocalDate() + ".mp4";
    }
}
