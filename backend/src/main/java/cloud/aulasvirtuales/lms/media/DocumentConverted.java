package cloud.aulasvirtuales.lms.media;

import java.util.Map;
import java.util.UUID;

/**
 * Class: DocumentConverted
 *
 * A conversion ended well; published after the commit that marks it ready.
 *
 * Parameters:
 *
 *    jobId       - Conversion.
 *    tenantId    - Institution, or null for a platform test.
 *    reference   - The caller's reference.
 *    markdownKey - Storage key of {@code document.md}.
 *    jsonKey     - Storage key of {@code document.json}.
 *    images      - Image path as written in the documents ({@code figures[].path}) to its storage key.
 *    pages       - Pages of the document.
 *    ocr         - Whether OCR was asked for.
 */
public record DocumentConverted(UUID jobId, UUID tenantId, String reference, String markdownKey, String jsonKey,
                                Map<String, String> images, int pages, boolean ocr) { }
