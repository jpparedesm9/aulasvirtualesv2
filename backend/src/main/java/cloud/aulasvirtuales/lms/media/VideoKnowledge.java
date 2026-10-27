package cloud.aulasvirtuales.lms.media;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Conocimiento de los vídeos del servicio (transcripción, resumen, capítulos) y búsqueda por significado en sus chunks (spec
 * VIDEO_SERVICE §3.9). Todo de la institución del contexto (RLS + filtro explícito): otra institución nunca ve nada. El módulo
 * {@code media} no conoce cursos ni ítems: quien llama resuelve qué vídeos puede ver el usuario. Ningún método llama a la IA; el vector
 * de la consulta lo calcula quien llama con {@code AiGateway.embed} fuera de toda transacción.
 */
public interface VideoKnowledge {
    /** Conocimiento del vídeo, si lo tiene. */
    Optional<VideoKnowledgeView> knowledge(UUID videoId);
    /** Markdown del análisis ({@code knowledge.md}), si lo hay. Se descarga, nunca se renderiza. */
    Optional<String> markdown(UUID videoId);
    /** De esos vídeos, los que tienen conocimiento (una sola consulta). */
    Set<UUID> withKnowledge(Collection<UUID> videoIds);
    /** ¿Tiene alguno de esos vídeos algún vector, del modelo que sea? (si no, buscar no tiene sentido: no se gasta embedding). */
    boolean hasAnyChunkVectors(Collection<UUID> videoIds);
    /** ¿Tiene alguno de esos vídeos vectores del modelo y las dimensiones dados? */
    boolean hasChunkVectors(Collection<UUID> videoIds, String modelId, int dimensions);
    /**
     * Hasta {@code limit} chunks de esos vídeos por parecido con {@code query} (vector del modelo {@code modelId}; dimensiones =
     * {@code query.length}), de mayor a menor; candidatos ≤ 2 000. Sin vídeos o con una consulta de norma cero, lista vacía.
     */
    List<VideoChunkHit> searchChunks(Collection<UUID> videoIds, String modelId, float[] query, int limit);
}
