package cloud.aulasvirtuales.lms.media;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Class: DocumentConversionView
 *
 * State of one conversion. {@code status} is {@code SUBMITTING}, {@code PROCESSING}, {@code READY} or {@code FAILED}; the results of a
 * {@code READY} one are under {@code storagePrefix} ({@code document.md}, {@code document.json} and {@code images/}).
 */
public record DocumentConversionView(UUID id, UUID tenantId, String reference, String filename, String contentType, long sizeBytes,
                                     String status, boolean ocr, Integer pages, Integer scannedPages, Integer imageCount,
                                     List<String> warnings, String errorCode, String errorMessage, String storagePrefix,
                                     Instant createdAt, Instant finishedAt) { }
