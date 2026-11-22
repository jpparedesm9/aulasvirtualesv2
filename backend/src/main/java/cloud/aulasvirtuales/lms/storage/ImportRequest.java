package cloud.aulasvirtuales.lms.storage;

import java.util.UUID;

/**
 * Class: ImportRequest
 *
 * Metadatos del asset que nace de un objeto que ya existe fuera de {@link Assets} (otro bucket o una URL). {@code filename},
 * {@code contentType}, {@code purpose} y {@code visibility} son obligatorios; {@code ownerUserId} puede ser nulo (asset sin dueño).
 */
public record ImportRequest(String filename, String contentType, AssetPurpose purpose, UploadRequest.Visibility visibility, UUID ownerUserId) { }
