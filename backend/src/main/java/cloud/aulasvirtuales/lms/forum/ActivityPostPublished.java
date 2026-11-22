package cloud.aulasvirtuales.lms.forum;

import java.util.UUID;

/**
 * Class: ActivityPostPublished
 *
 * Evento que se publica (en la misma transacción) cuando quien NO modera crea un tema o una respuesta en el espacio de una actividad del
 * foro. {@code onTime} es {@code true} solo si la actividad tiene fecha de entrega y el mensaje se creó en ella o antes (el límite
 * exacto cuenta como a tiempo); sin fecha de entrega es {@code false}.
 */
public record ActivityPostPublished(UUID userId, UUID courseId, UUID spaceId, UUID postId, boolean onTime) { }
