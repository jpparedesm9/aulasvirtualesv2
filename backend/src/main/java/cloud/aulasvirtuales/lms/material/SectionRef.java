package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Referencia a una sección (unidad) del curso para otros módulos; {@code live}: visible para los estudiantes en el instante consultado. */
public record SectionRef(UUID id, UUID courseId, String title, int position, boolean live) { }
