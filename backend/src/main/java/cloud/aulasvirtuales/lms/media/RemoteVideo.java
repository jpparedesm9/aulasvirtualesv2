package cloud.aulasvirtuales.lms.media;

/** Vídeo ya creado en Bunny y aún sin registrar (o descartado): biblioteca, GUID y colección de la institución. */
public record RemoteVideo(String libraryId, String guid, String collectionId) { }
