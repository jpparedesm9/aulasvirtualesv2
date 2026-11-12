package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Lo que otros módulos (el certificado) necesitan saber del avance de un curso. No comprueba permisos: quien llama ya los validó. */
public interface CourseCompletion {
    record RequiredItem(UUID itemId, UUID sectionId, ItemKind kind, String title, int sectionPosition, int position) { }

    /** Ítems vivos en {@code at} (sección e ítem vivos), que no son PAGE y están marcados obligatorios, en el orden del curso. Sin sesión: bajo el TenantContext. */
    List<RequiredItem> requiredLiveItems(UUID courseId, Instant at);

    /** Para cada usuario, los ítems del curso que tiene completados (vacío si ninguno). */
    Map<UUID, Set<UUID>> completedItems(UUID courseId, Collection<UUID> userIds);
}
