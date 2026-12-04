package cloud.aulasvirtuales.lms.media.internal.web;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Class: DocumentsDtos
 *
 * REST bodies of the documents service screens.
 */
public final class DocumentsDtos {
    private DocumentsDtos() { }

    /** Absent fields are left unchanged; a blank key keeps the current one. */
    public record DocumentsUpdate(@Size(max = 300) String apiKey, @Pattern(regexp = "on|off") String ocr) { }

    /** Connection state; it never carries the key nor the secret. */
    public record DocumentsView(boolean configured, boolean apiKeySet, String projectId, boolean webhookReady, boolean webhookRegistered,
                                String webhookUrl, boolean ocr) { }

    /** One "Test OCR" run; {@code durationMs} is null until it ends. */
    public record DocumentTestSummary(UUID id, String filename, long sizeBytes, String status, boolean ocr, Integer pages,
                                      Integer imageCount, Long durationMs, String errorCode, String errorMessage, Instant createdAt) { }

    public record DocumentTestList(boolean configured, boolean defaultOcr, List<DocumentTestSummary> items) { }

    /** Presigned link to one extracted image, valid 15 minutes. */
    public record ImageLink(String name, String url) { }

    /**
     * Everything a test returned. The previews are the first 200 KB of {@code document.md} and {@code document.json} as text, not
     * interpreted; they and the links are null unless the test is ready.
     */
    public record DocumentTestDetail(DocumentTestSummary summary, String markdownPreview, boolean markdownTruncated, String jsonPreview,
                                     boolean jsonTruncated, List<ImageLink> images, List<String> warnings, String markdownUrl,
                                     String jsonUrl) { }
}
