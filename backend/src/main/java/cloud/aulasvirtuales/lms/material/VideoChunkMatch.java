package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/**
 * Un acierto de {@link Materials#searchVideoChunks}: el ítem visible que contiene el vídeo y el chunk ({@code chunkId} del servicio,
 * {@code kind}, {@code chapter} o null, tramo en segundos, {@code snippet} ≤ 300 caracteres y {@code score}, coseno a 3 decimales).
 */
public record VideoChunkMatch(UUID itemId, String itemTitle, String chunkId, String kind, Integer chapter, double startSec, double endSec,
                              String snippet, double score) { }
