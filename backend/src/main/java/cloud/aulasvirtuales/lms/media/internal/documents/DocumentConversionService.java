package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.DocumentConversionRequest;
import cloud.aulasvirtuales.lms.media.DocumentConversionView;
import cloud.aulasvirtuales.lms.media.DocumentConversions;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.CreateDocumentRequest;
import com.kiwikoders.video.model.CreateDocumentResult;
import com.kiwikoders.video.model.DocumentOptions;
import com.kiwikoders.video.model.UploadTarget;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Class: DocumentConversionService
 *
 * Submission of a conversion, synchronous in the caller's request: create the document, upload the bytes to the signed URL and
 * complete the upload. No transaction is held while waiting for the service. Collection is done by {@code DocumentCollector}.
 */
@Service
class DocumentConversionService implements DocumentConversions {

    /** Largest file the service accepts. */
    private static final long MAX_SOURCE_BYTES = 250L * 1024 * 1024;
    private static final int EXPIRES_IN_DAYS = 7;
    private static final Duration FIRST_CHECK = Duration.ofSeconds(15);
    private static final String OFFICE = "application/vnd.openxmlformats-officedocument.";
    private static final Map<String, String> BY_EXTENSION = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("docx", OFFICE + "wordprocessingml.document"),
            Map.entry("pptx", OFFICE + "presentationml.presentation"),
            Map.entry("xlsx", OFFICE + "spreadsheetml.sheet"),
            Map.entry("html", "text/html"), Map.entry("htm", "text/html"),
            Map.entry("md", "text/markdown"), Map.entry("csv", "text/csv"), Map.entry("txt", "text/plain"),
            Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
            Map.entry("webp", "image/webp"), Map.entry("tif", "image/tiff"), Map.entry("tiff", "image/tiff"));
    private static final Set<String> CONTENT_TYPES = Set.copyOf(BY_EXTENSION.values());

    private static final Logger log = LoggerFactory.getLogger(DocumentConversionService.class);

    private final DocumentsConfigProvider config;
    private final DocumentJobStore store;
    private final VideoServiceClients clients;
    private final SignedUploader uploader;
    private final ObjectStorage storage;

    DocumentConversionService(DocumentsConfigProvider config, DocumentJobStore store, VideoServiceClients clients,
                              SignedUploader uploader, ObjectStorage storage) {
        this.config = config;
        this.store = store;
        this.clients = clients;
        this.uploader = uploader;
        this.storage = storage;
    }

    @Override
    public DocumentConversionView request(DocumentConversionRequest r) {
        DocumentsConfig c = config.require();
        String filename = cleanName(r.filename());
        String contentType = contentType(r.contentType(), filename);
        if (r.sizeBytes() <= 0 || !CONTENT_TYPES.contains(contentType)) {
            throw new DomainException(ErrorCode.DOCUMENT_FILE_INVALID);
        }
        if (r.sizeBytes() > MAX_SOURCE_BYTES) throw new DomainException(ErrorCode.DOCUMENT_FILE_TOO_LARGE);
        boolean ocr = r.ocr() != null ? r.ocr() : c.ocrRequested();
        UUID id = UUID.randomUUID();
        String prefix = (r.tenantId() == null ? "platform" : "t/" + r.tenantId()) + "/prv/documents/" + id + "/";
        String reference = r.reference() == null || r.reference().length() <= 200 ? r.reference() : r.reference().substring(0, 200);
        store.insert(id, r.tenantId(), reference, filename, contentType, r.sizeBytes(), ocr, prefix);
        submit(c, id, filename, contentType, ocr, r);
        return store.find(id, r.tenantId()).map(DocumentJob::view)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private void submit(DocumentsConfig c, UUID id, String filename, String contentType, boolean ocr, DocumentConversionRequest r) {
        String remoteId = null;
        try {
            CreateDocumentRequest create = CreateDocumentRequest.fromUpload(filename, r.sizeBytes(), contentType)
                    .externalId(id.toString())
                    .expiresInDays(EXPIRES_IN_DAYS)
                    // never "auto": with it every image and every scanned PDF fails
                    .options(DocumentOptions.builder().outputs(List.of("json", "md", "images")).ocr(ocr ? "force" : "off").build())
                    .build();
            CreateDocumentResult created = clients.callDocuments(c, client -> client.createDocument(create));
            remoteId = created.id();
            UploadTarget target = created.uploadTarget()
                    .orElseThrow(() -> new VideoServiceException(0, "INVALID_RESPONSE", "respuesta sin destino de subida"));
            boolean alive = store.setRemoteId(id, remoteId);
            if (alive) {
                uploader.put(target, c.apiBaseUrl(), r.content(), r.sizeBytes());
                String doc = remoteId;
                clients.callDocuments(c, client -> client.completeDocumentUpload(doc));
                alive = store.markProcessing(id, FIRST_CHECK);
            }
            if (!alive) deleteRemote(c, remoteId);   // deleted while submitting
        } catch (RuntimeException e) {
            String code = e instanceof VideoServiceException v ? v.code() : "SUBMIT_FAILED";
            String message = e instanceof VideoServiceException v && v.status() > 0 ? "HTTP " + v.status() : null;
            log.warn("No se pudo enviar el documento {}: {}", id, VideoServiceClients.safeDescription(e));
            store.markSubmitFailed(id, cut(code, 64), message, remoteId != null && deleteRemote(c, remoteId));
        }
    }

    /** Deletes the document and its files on the service, which also cancels its job; false if it could not. */
    boolean deleteRemote(DocumentsConfig c, String remoteId) {
        try {
            clients.callDocuments(c, client -> client.deleteDocument(remoteId, true));
            return true;
        } catch (VideoServiceException e) {
            if (e.isNotFound()) return true;
            // it expires by itself after EXPIRES_IN_DAYS
            log.warn("No se pudo borrar un documento en el servicio: {}", VideoServiceClients.safeDescription(e));
            return false;
        }
    }

    @Override
    public Optional<DocumentConversionView> find(UUID id, UUID tenantId) {
        return store.find(id, tenantId).map(DocumentJob::view);
    }

    @Override
    public List<DocumentConversionView> list(UUID tenantId, int limit) {
        return store.list(tenantId, limit).stream().map(DocumentJob::view).toList();
    }

    @Override
    public void delete(UUID id, UUID tenantId) {
        DocumentJob job = store.find(id, tenantId).orElse(null);
        if (job == null) return;
        // files first: if the storage fails the row stays and the deletion can be repeated
        deleteFiles(job.storagePrefix());
        store.delete(id, tenantId);
        DocumentsConfig c = config.current();
        if (job.remoteId() != null && !job.remoteDeleted() && c.isConfigured()) deleteRemote(c, job.remoteId());
        try {
            deleteFiles(job.storagePrefix());   // whatever a collection running at the same time wrote meanwhile
        } catch (RuntimeException e) {
            log.warn("No se pudieron revisar los archivos de un documento borrado ({}): {}", id, e.getClass().getSimpleName());
        }
    }

    private void deleteFiles(String prefix) {
        storage.deleteAll(storage.listKeys(prefix));
    }

    /** Last segment, without control or format characters, at most 255 characters keeping the extension. */
    private static String cleanName(String raw) {
        String s = raw == null ? "" : raw.substring(Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\')) + 1);
        s = s.replaceAll("[\\p{Cc}\\p{Cf}\\u2028\\u2029]", "").strip();
        if (s.isEmpty()) return "documento";
        if (s.length() <= 255) return s;
        int dot = s.lastIndexOf('.');
        String extension = dot > 0 && s.length() - dot <= 16 ? s.substring(dot) : "";
        return s.substring(0, 255 - extension.length()) + extension;
    }

    private static String contentType(String raw, String filename) {
        String type = raw == null ? "" : raw.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (CONTENT_TYPES.contains(type)) return type;
        // browsers send aliases (a .csv as application/vnd.ms-excel) or nothing useful: the extension decides then
        int dot = filename.lastIndexOf('.');
        return BY_EXTENSION.getOrDefault(filename.substring(dot + 1).toLowerCase(Locale.ROOT), type);
    }

    private static String cut(String s, int max) { return s.length() <= max ? s : s.substring(0, max); }
}
