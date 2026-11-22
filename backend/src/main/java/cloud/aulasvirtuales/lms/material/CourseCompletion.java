package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: CourseCompletion
 *
 * Lo que otros módulos (el certificado) necesitan saber del avance de un curso. No comprueba permisos: quien llama ya los validó.
 * Implementa {@code CourseCompletionQueries}.
 */
public interface CourseCompletion {
    /**
     * Class: RequiredItem
     *
     * Un ítem obligatorio y vivo del curso, con la posición de su sección y la suya para ordenarlo.
     */
    record RequiredItem(UUID itemId, UUID sectionId, ItemKind kind, String title, int sectionPosition, int position) { }

    /**
     * Function: requiredLiveItems
     *
     * Ítems vivos en {@code at} (sección e ítem vivos), que no son PAGE y están marcados obligatorios, en el orden del curso (posición de
     * la sección y después la del ítem). Sin sesión: bajo el TenantContext.
     */
    List<RequiredItem> requiredLiveItems(UUID courseId, Instant at);

    /**
     * Function: completedItems
     *
     * Para cada usuario pedido, los ítems del curso que tiene completados (conjunto vacío si ninguno; todos los pedidos aparecen).
     */
    Map<UUID, Set<UUID>> completedItems(UUID courseId, Collection<UUID> userIds);
}
