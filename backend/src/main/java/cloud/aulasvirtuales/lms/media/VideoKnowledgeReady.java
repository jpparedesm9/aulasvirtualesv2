package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/**
 * El conocimiento del análisis {@code arev} de un vídeo del servicio de vídeo quedó ingerido (resumen, capítulos, transcripción y chunks;
 * spec VIDEO_SERVICE §3.9). Se publica tras el commit de la ingesta: sirve para invalidar cachés del ítem, no para bloquear filas.
 */
public record VideoKnowledgeReady(UUID videoId, UUID tenantId, int arev) { }
