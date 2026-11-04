package cloud.aulasvirtuales.lms.storage;

import java.util.UUID;

/** Metadatos del asset que nace de un objeto que ya existe fuera de {@link Assets} (otro bucket o una URL). Todos obligatorios. */
public record ImportRequest(String filename, String contentType, AssetPurpose purpose, UploadRequest.Visibility visibility, UUID ownerUserId) { }
