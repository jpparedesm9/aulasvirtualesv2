package cloud.aulasvirtuales.lms.storage;

import java.util.UUID;

/**
 * Class: ImportRequest
 *
 * Metadata of the asset that is born from an object that already exists outside {@link Assets} (another bucket or a URL). {@code filename},
 * {@code contentType}, {@code purpose} and {@code visibility} are required; {@code ownerUserId} may be null (asset without an owner).
 */
public record ImportRequest(String filename, String contentType, AssetPurpose purpose, UploadRequest.Visibility visibility, UUID ownerUserId) { }
