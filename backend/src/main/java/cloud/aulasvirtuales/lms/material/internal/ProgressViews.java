package cloud.aulasvirtuales.lms.material.internal;

import java.util.List;
import java.util.UUID;

/** Vistas de salida del progreso (JSON). */
public final class ProgressViews {

    private ProgressViews() { }

    public record ItemState(UUID itemId, boolean completed, int position) { }
    public record Counts(int done, int total, int percent) { }
    public record SectionProgress(UUID sectionId, Counts counts) { }
    /** {@code tracked=false}: quien edita o no está matriculado no acumula progreso (respuesta 200 vacía). */
    public record CourseProgress(boolean tracked, Counts course, List<SectionProgress> sections, List<ItemState> items) { }
    public record ParticipantProgress(UUID userId, int done, int total, int percent) { }
}
