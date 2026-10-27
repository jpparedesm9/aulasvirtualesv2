package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/**
 * Un acierto de la búsqueda en los chunks de los vídeos: {@code videoId} local, {@code chunkId} del servicio
 * ({@code <vid>:a<arev>:…}), {@code kind} del chunk, {@code chapter} (puede ser null), tramo en segundos, {@code snippet} (≤ 300
 * caracteres del texto) y {@code score}, el parecido de coseno en [-1, 1].
 */
public record VideoChunkHit(UUID videoId, String chunkId, String kind, Integer chapter, double startSec, double endSec, String snippet,
                            double score) { }
