package cloud.aulasvirtuales.lms.media;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: DocumentConversions
 *
 * "Convert this file": text, JSON and images stored in the platform's private storage, and a {@link DocumentConverted} or
 * {@link DocumentConversionFailed} event when the conversion ends. A null {@code tenantId} means the platform console tests; every
 * operation only sees the rows of the {@code tenantId} given. The events arrive on a scheduler thread with no tenant context.
 */
public interface DocumentConversions {

    /**
     * Function: request
     *
     * Sends the file to the documents service before returning. A failure of the service or of the upload does not throw: the view
     * comes back {@code FAILED} with the code. Call it outside a transaction.
     *
     * Parameters:
     *
     *    r - File and options.
     *
     * Returns:
     *
     *    The conversion, {@code PROCESSING} or {@code FAILED}.
     *
     * Throws:
     *
     *    DomainException with {@code DOCUMENTS_NOT_CONFIGURED}, {@code DOCUMENT_FILE_INVALID} or {@code DOCUMENT_FILE_TOO_LARGE};
     *    nothing is stored.
     */
    DocumentConversionView request(DocumentConversionRequest r);

    /** The conversion, if it exists and belongs to {@code tenantId}. */
    Optional<DocumentConversionView> find(UUID id, UUID tenantId);

    /** The most recent conversions of {@code tenantId}, at most {@code limit}. */
    List<DocumentConversionView> list(UUID tenantId, int limit);

    /**
     * Deletes the conversion and its files and cancels it on the service; nothing happens if it is not of {@code tenantId}. Like
     * {@link #request}, call it outside a transaction.
     */
    void delete(UUID id, UUID tenantId);
}
