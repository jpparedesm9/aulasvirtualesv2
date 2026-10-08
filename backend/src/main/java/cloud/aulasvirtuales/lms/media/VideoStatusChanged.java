package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/**
 * El estado de un vídeo cambió tras releerlo en Bunny (webhook o sondeo). Se publica dentro de la transacción que lo guarda;
 * quien reaccione bloqueando otras filas debe hacerlo tras el commit (orden de bloqueos curso → vídeo).
 */
public record VideoStatusChanged(UUID videoId, VideoStatus status) { }
