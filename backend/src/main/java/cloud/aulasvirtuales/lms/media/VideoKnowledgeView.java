package cloud.aulasvirtuales.lms.media;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Conocimiento de un vídeo del servicio (spec VIDEO_SERVICE §3.9) para otros módulos. {@code videoId} es el id local
 * ({@code media_video.id}); el resto sale tal cual de {@code knowledge.json}: {@code summary} {@code {oneLine, paragraph, detailed}},
 * {@code chapters}, {@code concepts}, {@code highlights} y {@code questions} arrays, {@code transcript} {@code {segments:[…]}}. Texto
 * escrito por un modelo: se muestra siempre como texto plano. {@code language} puede ser null.
 */
public record VideoKnowledgeView(UUID videoId, int arev, String language, String outputLanguage, double durationSec, JsonNode summary,
                                 JsonNode chapters, JsonNode concepts, JsonNode highlights, JsonNode questions, JsonNode transcript,
                                 boolean hasMarkdown) { }
