package cloud.aulasvirtuales.lms.media;

import java.util.UUID;
import org.springframework.core.io.InputStreamSource;

/**
 * Class: DocumentConversionRequest
 *
 * Parameters:
 *
 *    filename    - Name of the file; only its last segment is used.
 *    contentType - MIME type; if missing or {@code application/octet-stream} it is taken from the extension.
 *    sizeBytes   - Exact length of the content.
 *    content     - The bytes; read once while the request runs.
 *    tenantId    - Owning institution, or null for a platform test.
 *    reference   - Free text of the caller, returned in the events (at most 200 characters).
 *    ocr         - Read scanned pages and images; null means the platform setting.
 */
public record DocumentConversionRequest(String filename, String contentType, long sizeBytes, InputStreamSource content, UUID tenantId,
                                        String reference, Boolean ocr) { }
