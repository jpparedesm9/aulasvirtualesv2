package cloud.aulasvirtuales.lms.media.internal.videoservice;

import tools.jackson.databind.JsonNode;

/**
 * Conocimiento validado de un análisis ({@code knowledge.json}, spec VIDEO_SERVICE §2.8), tal como se guarda en {@code media_video_knowledge}.
 * {@code videoId} es el id del servicio ({@code vid_…}); {@code analysisId} el {@code van_…} de la API. Los bloques JSON se guardan tal cual
 * llegan (texto escrito por un modelo: se muestra siempre como texto plano). {@code summary} es un objeto {@code {oneLine, paragraph, detailed}};
 * {@code chapters}, {@code concepts}, {@code highlights} y {@code questions} son arrays; {@code transcript} es {@code {segments:[…]}};
 * {@code inputs} puede ser null. {@code language} puede ser null.
 */
public record KnowledgeDoc(String analysisId, String videoId, int arev, String language, String outputLanguage, double durationSec,
                           JsonNode summary, JsonNode chapters, JsonNode concepts, JsonNode highlights, JsonNode questions,
                           JsonNode transcript, JsonNode inputs) { }
