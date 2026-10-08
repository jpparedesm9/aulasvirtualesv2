package cloud.aulasvirtuales.lms.media.internal;

/** Lo que interesa de GET /library/{id}/videos/{guid}. {@code status} es el código de la API (no el del webhook). */
public record BunnyVideo(String guid, int status, int length, long storageSize, int encodeProgress, String thumbnailFileName) { }
