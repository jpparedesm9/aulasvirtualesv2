package cloud.aulasvirtuales.lms.media.internal.videoservice;

/**
 * Una línea válida de {@code chunks.jsonl} (spec VIDEO_SERVICE §2.8): {@code chunkId} = {@code <videoId>:a<arev>:c<NNNN>} (estable dentro
 * de un {@code arev}), {@code kind} ∈ {@code transcript|visual|chapter|summary|concept}, {@code chapter} entero o null,
 * {@code 0 ≤ startSec < endSec}, {@code text} no vacío, {@code lang} o null.
 */
public record ChunkLine(String chunkId, String kind, Integer chapter, double startSec, double endSec, String text, String lang) { }
