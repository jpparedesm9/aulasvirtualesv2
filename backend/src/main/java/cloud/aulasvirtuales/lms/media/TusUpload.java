package cloud.aulasvirtuales.lms.media;

/** Credencial temporal de subida TUS directa del navegador (spec §5). {@code videoId} es el GUID de Bunny; {@code expire} en segundos Unix. */
public record TusUpload(String libraryId, String videoId, String endpoint, String signature, long expire, String collectionId) { }
