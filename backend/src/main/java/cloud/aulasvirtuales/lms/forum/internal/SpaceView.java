package cloud.aulasvirtuales.lms.forum.internal;

import java.util.UUID;

/** Espacio (muro) del foro de un curso. {@code writable} ya aplica la regla de solo lectura (spec §4) al instante evaluado. */
public record SpaceView(UUID id, UUID courseId, boolean writable, boolean reopened) { }
