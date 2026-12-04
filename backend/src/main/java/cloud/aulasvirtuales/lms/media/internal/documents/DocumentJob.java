package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.DocumentConversionView;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Class: DocumentJob
 *
 * One row of {@code media_document_job}.
 */
record DocumentJob(UUID id, UUID tenantId, String reference, String filename, String contentType, long sizeBytes, boolean ocr,
                   String status, String remoteId, boolean remoteDeleted, Integer pages, Integer scannedPages, Integer imageCount,
                   List<String> warnings, String errorCode, String errorMessage, String storagePrefix, int failures,
                   Instant createdAt, Instant submittedAt, Instant finishedAt) {

    DocumentConversionView view() {
        return new DocumentConversionView(id, tenantId, reference, filename, contentType, sizeBytes, status, ocr, pages, scannedPages,
                imageCount, warnings, errorCode, errorMessage, storagePrefix, createdAt, finishedAt);
    }
}
