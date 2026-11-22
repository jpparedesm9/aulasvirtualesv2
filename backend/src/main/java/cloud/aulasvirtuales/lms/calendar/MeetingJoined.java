package cloud.aulasvirtuales.lms.calendar;

import java.util.UUID;

/**
 * Class: MeetingJoined
 *
 * Evento: la persona entró a la reunión en línea de un evento de curso ({@code MeetingService.join}, después de registrar la entrada). Se publica en
 * cada entrada, también al volver a entrar; los eventos de institución (sin curso) no lo publican. Sin transacción envolvente: quien lo
 * escuche abre la suya.
 */
public record MeetingJoined(UUID eventId, UUID courseId, UUID userId) { }
