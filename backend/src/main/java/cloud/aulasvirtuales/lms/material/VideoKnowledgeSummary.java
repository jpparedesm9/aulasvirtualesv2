package cloud.aulasvirtuales.lms.material;

import java.util.List;
import java.util.UUID;

/**
 * Resumen del conocimiento de un ítem de vídeo visible del curso (spec VIDEO_SERVICE §3.9, para el futuro tutor de IA): título del
 * ítem, la frase de resumen ({@code summary.oneLine}, puede ser null) y los capítulos con su inicio en segundos.
 */
public record VideoKnowledgeSummary(UUID itemId, String title, String oneLine, List<Chapter> chapters) {
    public record Chapter(String title, double startSec) { }
}
