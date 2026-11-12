package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/**
 * La persona completó un ítem del curso: se publica (en la transacción del acto, con {@code ApplicationEventPublisher}) solo al pasar de
 * no completado a completado, sea a mano (MANUAL), por el umbral de un vídeo o por participar en una actividad (AUTO). Completar uno ya
 * completado o descompletarlo no lo publica; descompletar y volver a completar sí.
 */
public record ItemCompleted(UUID courseId, UUID itemId, UUID userId) { }
