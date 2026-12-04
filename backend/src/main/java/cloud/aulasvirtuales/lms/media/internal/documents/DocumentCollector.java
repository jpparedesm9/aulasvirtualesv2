package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.DocumentConversionFailed;
import cloud.aulasvirtuales.lms.media.DocumentConverted;
import cloud.aulasvirtuales.lms.media.internal.videoservice.HubBlocks;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.Document;
import com.kiwikoders.video.model.DocumentArtifactFile;
import com.kiwikoders.video.model.DocumentArtifacts;
import com.kiwikoders.video.model.DocumentImageFile;
import com.kiwikoders.video.model.DocumentRun;
import com.kiwikoders.video.model.DocumentRunError;
import com.kiwikoders.video.model.DocumentRunStats;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: DocumentCollector
 *
 * Collects the conversions being processed: reads the document on the service and, when it is ready, stores {@code document.md},
 * {@code document.json} and the images in private storage, marks the row, publishes the event and deletes the remote document.
 *
 * Two instances share the table, so each job is taken with a lease ({@code lease_token}) and every later write requires that
 * token: the instance that lost it discards its work and publishes nothing. While a job is leased its {@code next_check_at} is
 * null, so a webhook that arrives meanwhile is kept.
 */
@Component
public class DocumentCollector {

    private static final Duration DEADLINE = Duration.ofHours(2);
    private static final int MAX_FAILURES = 10;
    private static final long MIB = 1024L * 1024;
    private static final long MAX_JSON_BYTES = 32 * MIB;
    private static final long MAX_MARKDOWN_BYTES = 8 * MIB;
    private static final long MAX_IMAGE_BYTES = 16 * MIB;
    private static final long MAX_TOTAL_BYTES = 200 * MIB;
    private static final int MAX_IMAGES = 500;
    private static final Duration KEEP_TESTS = Duration.ofDays(7);
    /** The only image names ever turned into a storage key: nothing coming from the service can climb out of the prefix. */
    private static final Pattern IMAGE_NAME = Pattern.compile("^images/extracted/([0-9a-f]{64}\\.png)$");
    private static final Pattern SAFE_CODE = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final Pattern URL = Pattern.compile("(?i)\\b[a-z][a-z0-9+.-]*://\\S+");
    private static final Pattern SIGNATURE = Pattern.compile("(?i)\\S*(x-amz-|signature=)\\S*");
    private static final Pattern API_KEY = Pattern.compile("(vp_|whsec_)[A-Za-z0-9_-]{8,}");

    private static final Logger log = LoggerFactory.getLogger(DocumentCollector.class);

    private final DocumentJobStore store;
    private final DocumentsConfigProvider config;
    private final VideoServiceClients clients;
    private final DocumentConversionService conversions;
    private final ObjectStorage storage;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    DocumentCollector(DocumentJobStore store, DocumentsConfigProvider config, VideoServiceClients clients,
                      DocumentConversionService conversions, ObjectStorage storage, ApplicationEventPublisher events,
                      PlatformTransactionManager txManager) {
        this.store = store;
        this.config = config;
        this.clients = clients;
        this.conversions = conversions;
        this.storage = storage;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Output that is refused for good: over a cap or not what the contract says. */
    private static final class Rejected extends RuntimeException {
        private final String code;

        private Rejected(String code) {
            super(code);
            this.code = code;
        }
    }

    /** Our own storage did not take a file: it says nothing about the conversion, so it never counts against it. */
    private static final class StorageUnavailable extends RuntimeException {
        private StorageUnavailable(RuntimeException cause) { super(cause); }
    }

    /** The lease is no longer ours: another instance took the job or it was deleted. */
    private static final class LeaseLost extends RuntimeException { }

    private record Stored(String markdownKey, String jsonKey, Map<String, String> images, int imageCount, long bytes) { }

    /**
     * Function: tick
     *
     * One round: gives up submissions left halfway and checks the jobs that are due.
     *
     * Returns:
     *
     *    How many jobs ended (ready or failed) in this call.
     */
    public int tick() {
        DocumentsConfig c = config.current();
        int finished = 0;
        for (DocumentJob job : store.failInterruptedSubmissions()) {
            if (job.remoteId() != null && c.isConfigured() && conversions.deleteRemote(c, job.remoteId())) {
                store.setRemoteDeleted(job.id());
            }
            publish(new DocumentConversionFailed(job.id(), job.tenantId(), job.reference(), job.errorCode()));
            finished++;
        }
        UUID token = UUID.randomUUID();
        for (DocumentJob job : store.lease(token)) {
            try {
                if (collect(c, job, token)) finished++;
            } catch (RuntimeException e) {
                // the lease expires and another round takes the job again
                log.warn("No se pudo recoger el documento {}: {}", job.id(), VideoServiceClients.safeDescription(e));
            }
        }
        return finished;
    }

    /** Deletes the platform tests older than seven days, with their files. */
    public void cleanup() {
        for (UUID id : store.platformTestsOlderThan(KEEP_TESTS)) {
            try {
                conversions.delete(id, null);
            } catch (RuntimeException e) {
                log.warn("No se pudo borrar la prueba de documentos {}: {}", id, VideoServiceClients.safeDescription(e));
            }
        }
    }

    private boolean collect(DocumentsConfig c, DocumentJob job, UUID token) {
        // renewing at the start also covers the wait behind the other jobs of the same round
        if (!store.renewLease(job.id(), token)) return false;
        Duration age = Duration.between(job.submittedAt(), Instant.now());
        boolean late = age.compareTo(DEADLINE) >= 0;
        if (!c.isConfigured()) {
            if (late) return fail(c, job, token, "TIMEOUT", null);
            store.reschedule(job.id(), token, delay(age), job.failures());
            return false;
        }
        try {
            Document doc = clients.callDocuments(c, client -> client.getDocument(job.remoteId()));
            if (doc.isReady()) return finish(c, job, token, doc);
            if (doc.isTerminalFailure()) {
                DocumentRunError error = doc.error() != null || doc.run() == null ? doc.error() : doc.run().error();
                String code = error == null || error.code() == null || !SAFE_CODE.matcher(error.code()).matches()
                        ? "REMOTE_FAILED" : error.code();
                return fail(c, job, token, code, error == null ? null : clean(error.message(), 500));
            }
            if (late) return fail(c, job, token, "TIMEOUT", null);
            store.reschedule(job.id(), token, delay(age), job.failures());
            return false;
        } catch (LeaseLost e) {
            discard(job);
            return false;
        } catch (Rejected e) {
            return fail(c, job, token, e.code, null);
        } catch (StorageUnavailable e) {
            // the finished conversion waits on the service until the storage is back, bounded by the deadline
            log.warn("No se pudo guardar el documento {}: {}", job.id(), e.getCause().getClass().getSimpleName());
            if (late) return fail(c, job, token, "TIMEOUT", null);
            store.reschedule(job.id(), token, delay(age), job.failures());
            return false;
        } catch (VideoServiceException e) {
            if ("ARTIFACT_TOO_LARGE".equals(e.code())) return fail(c, job, token, "OUTPUT_TOO_LARGE", null);
            if (late) return fail(c, job, token, "TIMEOUT", null);
            boolean waits = e.isTransient() || HubBlocks.waitsForTheHub(e);
            return retry(c, job, token, age, waits ? job.failures() : job.failures() + 1, e.code(), e);
        } catch (RuntimeException e) {
            if (late) return fail(c, job, token, "TIMEOUT", null);
            return retry(c, job, token, age, job.failures() + 1, "COLLECT_FAILED", e);
        }
    }

    private boolean retry(DocumentsConfig c, DocumentJob job, UUID token, Duration age, int failures, String code, RuntimeException cause) {
        log.warn("Recogida del documento {} aplazada: {}", job.id(), VideoServiceClients.safeDescription(cause));
        if (failures >= MAX_FAILURES) return fail(c, job, token, code != null && SAFE_CODE.matcher(code).matches() ? code : "FAILED", null);
        store.reschedule(job.id(), token, delay(age), failures);
        return false;
    }

    private boolean finish(DocumentsConfig c, DocumentJob job, UUID token, Document doc) {
        Stored stored;
        try {
            stored = download(c, job, token, doc);
        } catch (LeaseLost e) {
            throw e;
        } catch (RuntimeException e) {
            // no partial results, unless another instance now owns the job and is writing the same keys
            if (!store.renewLease(job.id(), token)) throw new LeaseLost();
            try {
                deleteFiles(job);
            } catch (RuntimeException cleanup) {
                // the next attempt writes the same keys again; the original failure is the one that matters
                log.warn("No se pudieron borrar los archivos parciales del documento {}: {}", job.id(), cleanup.getClass().getSimpleName());
            }
            throw e;
        }
        DocumentRun run = doc.run();
        DocumentRunStats stats = run == null ? null : run.stats();
        int pages = doc.pages() != null ? doc.pages() : stats != null && stats.pages() != null ? stats.pages() : 0;
        List<String> warnings = stats == null || stats.warnings() == null ? List.of()
                : stats.warnings().stream().limit(50).map(w -> clean(w, 200)).toList();
        boolean mine = store.markReady(job.id(), token, pages, stats == null ? null : stats.scannedPages(), stored.imageCount(),
                stored.bytes(), warnings);
        if (!mine) throw new LeaseLost();
        publish(new DocumentConverted(job.id(), job.tenantId(), job.reference(), stored.markdownKey(), stored.jsonKey(),
                stored.images(), pages, job.ocr()));
        if (conversions.deleteRemote(c, job.remoteId())) store.setRemoteDeleted(job.id());
        return true;
    }

    /** Downloads one artifact at a time and stores it, so the whole output is never held in memory. */
    private Stored download(DocumentsConfig c, DocumentJob job, UUID token, Document doc) {
        if (doc.currentRun() == null) throw new VideoServiceException(0, "INVALID_RESPONSE", "documento listo sin ejecución");
        int run = doc.currentRun();
        DocumentArtifacts artifacts = clients.callDocuments(c, client -> client.getDocumentArtifactsWithImages(job.remoteId(), run));
        DocumentArtifactFile json = artifacts.file("document.json").orElseThrow(() -> new Rejected("OUTPUT_INVALID"));
        DocumentArtifactFile markdown = artifacts.file("document.md").orElseThrow(() -> new Rejected("OUTPUT_INVALID"));
        List<DocumentImageFile> images = artifacts.images() == null ? List.of() : artifacts.images();
        if (images.size() > MAX_IMAGES) throw new Rejected("OUTPUT_TOO_LARGE");
        // every name is checked before anything is written
        Map<String, DocumentImageFile> byKey = new LinkedHashMap<>();
        Map<String, String> paths = new LinkedHashMap<>();
        for (DocumentImageFile image : images) {
            var name = IMAGE_NAME.matcher(image.name() == null ? "" : image.name());
            if (!name.matches()) throw new Rejected("OUTPUT_INVALID");
            String key = job.storagePrefix() + "images/" + name.group(1);
            byKey.putIfAbsent(key, image);
            if (image.path() != null) paths.put(image.path(), key);
        }
        String jsonKey = job.storagePrefix() + "document.json";
        String markdownKey = job.storagePrefix() + "document.md";
        long total = store(c, job, token, json.url(), jsonKey, "application/json", MAX_JSON_BYTES, 0);
        total = store(c, job, token, markdown.url(), markdownKey, "text/markdown; charset=utf-8", MAX_MARKDOWN_BYTES, total);
        for (var image : byKey.entrySet()) {
            total = store(c, job, token, image.getValue().url(), image.getKey(), "image/png", MAX_IMAGE_BYTES, total);
        }
        return new Stored(markdownKey, jsonKey, Map.copyOf(paths), byKey.size(), total);
    }

    private long store(DocumentsConfig c, DocumentJob job, UUID token, String url, String key, String contentType, long cap,
                       long total) {
        long remaining = MAX_TOTAL_BYTES - total;
        if (remaining <= 0) throw new Rejected("OUTPUT_TOO_LARGE");
        if (!store.renewLease(job.id(), token)) throw new LeaseLost();
        byte[] bytes = clients.callDocuments(c, client -> client.downloadArtifact(url, Math.min(cap, remaining)));
        try {
            storage.putStream(key, contentType, new ByteArrayInputStream(bytes), bytes.length);
        } catch (RuntimeException e) {
            throw new StorageUnavailable(e);
        }
        return total + bytes.length;
    }

    private boolean fail(DocumentsConfig c, DocumentJob job, UUID token, String code, String message) {
        if (!store.markFailed(job.id(), token, code, message)) {
            discard(job);
            return false;
        }
        try {
            deleteFiles(job);
        } catch (RuntimeException e) {
            log.warn("No se pudieron borrar los archivos del documento {}: {}", job.id(), e.getClass().getSimpleName());
        }
        publish(new DocumentConversionFailed(job.id(), job.tenantId(), job.reference(), code));
        // deleting also cancels its job, so a held one does not run later and spend GPU
        if (c.isConfigured() && conversions.deleteRemote(c, job.remoteId())) store.setRemoteDeleted(job.id());
        return true;
    }

    /** The lease was lost: if the conversion was deleted, whatever was written goes away; otherwise its new owner deals with it. */
    private void discard(DocumentJob job) {
        if (!store.exists(job.id())) deleteFiles(job);
    }

    private void deleteFiles(DocumentJob job) {
        storage.deleteAll(storage.listKeys(job.storagePrefix()));
    }

    /**
     * Published once the row is committed, inside its own transaction so transactional listeners also receive it. A listener that
     * throws is logged and does not change the result.
     */
    private void publish(Object event) {
        try {
            tx.executeWithoutResult(status -> events.publishEvent(event));
        } catch (RuntimeException e) {
            log.warn("Un oyente del evento {} falló: {}", event.getClass().getSimpleName(), e.getClass().getSimpleName());
        }
    }

    private static Duration delay(Duration age) {
        if (age.compareTo(Duration.ofMinutes(2)) < 0) return Duration.ofSeconds(15);
        if (age.compareTo(Duration.ofMinutes(10)) < 0) return Duration.ofSeconds(30);
        if (age.compareTo(Duration.ofMinutes(30)) < 0) return Duration.ofSeconds(60);
        return Duration.ofMinutes(5);
    }

    /** Text from the service made safe to store: no URLs, signatures, keys or control characters, cut to {@code max}. */
    private static String clean(String text, int max) {
        if (text == null) return null;
        String s = text.replaceAll("[\\p{Cc}\\p{Cf}]", " ");
        s = URL.matcher(s).replaceAll("<url>");
        s = SIGNATURE.matcher(s).replaceAll("<url>");
        s = API_KEY.matcher(s).replaceAll("<key>");
        return s.length() <= max ? s : s.substring(0, max);
    }
}
