package cloud.aulasvirtuales.lms.forum.internal;

import java.util.UUID;

/**
 * Espacio del foro de un curso: su muro ({@link Kind#WALL}, uno por curso) o el de una actividad ({@link Kind#ACTIVITY}, varios) o el de comentarios de un vídeo S3 ({@link Kind#VIDEO}, uno por ítem).
 * {@code writable} ya aplica la regla de solo lectura (spec §4) al instante evaluado.
 */
public record SpaceView(UUID id, UUID courseId, Kind kind, boolean writable, boolean reopened) {

    /** Valores de {@code forum_space.kind}. */
    public enum Kind { WALL, ACTIVITY, VIDEO }
}
