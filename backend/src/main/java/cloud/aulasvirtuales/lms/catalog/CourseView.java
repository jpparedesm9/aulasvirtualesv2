package cloud.aulasvirtuales.lms.catalog;

import java.time.Instant;
import java.util.UUID;

/** Vista de un curso para otros módulos. {@code nodeId} es su nodo en el árbol de contextos (donde se asignan roles). */
public record CourseView(UUID id, UUID categoryId, long nodeId, String shortName, String fullName, String idNumber,
                         String summary, boolean visible, Instant startAt, Instant endAt) { }
