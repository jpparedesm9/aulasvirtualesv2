package cloud.aulasvirtuales.lms.media.internal.web;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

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
}
