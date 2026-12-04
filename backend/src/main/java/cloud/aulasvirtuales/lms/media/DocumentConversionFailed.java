package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/**
 * Class: DocumentConversionFailed
 *
 * A conversion that was accepted ended without result.
 */
public record DocumentConversionFailed(UUID jobId, UUID tenantId, String reference, String errorCode) { }
