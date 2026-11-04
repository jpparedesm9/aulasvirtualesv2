package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Avisos del calendario. Parámetros: {0} título, {1} fecha y hora en la zona del evento (con la zona), {2} lugar. El enlace abre
 * el evento en la pestaña Calendario del curso o, si es de institución, en el calendario general. No publica si no hay a quién.
 */
@Component
class EventNotifier {
    private static final Logger log = LoggerFactory.getLogger(EventNotifier.class);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("es"));

    private final Notifications notifications; private final EventAudience audience; private final TransactionTemplate newTx;

    EventNotifier(Notifications notifications, EventAudience audience, PlatformTransactionManager txm) {
        this.notifications = notifications; this.audience = audience;
        this.newTx = new TransactionTemplate(txm);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Evento nuevo (o primera ocurrencia de una serie, con {@code repeats}): a la audiencia salvo quien lo creó, tras el commit. */
    void created(EventStore.Row e, String repeats) {
        String suffix = repeats == null ? null : " · se repite " + repeats;
        afterCommit(e, () -> publish(CalendarNotificationTypes.CREATED, e, audience.recipients(e, e.createdBy()), suffix));
    }

    /** Recordatorio: a toda la audiencia, en la transacción del job (que ya marcó el evento como recordado). */
    void reminder(EventStore.Row e) { publish(CalendarNotificationTypes.REMINDER, e, audience.recipients(e, null), null); }

    /** La grabación de la reunión ya está en la biblioteca: solo a quien creó el evento, en la transacción de quien llama (la que la dejó {@code READY}). */
    void recordingReady(EventStore.Row e) {
        if (e.createdBy() == null) return;
        publish(CalendarNotificationTypes.RECORDING_READY, e, List.of(e.createdBy()), null);
    }

    /**
     * Cancelación: recibe la fila previa al borrado; los destinatarios se calculan ya y el aviso sale tras el commit. {@code suffix} (o nulo)
     * va tras la fecha en {1}: al borrar toda la serie, cuántas siguientes caen con ella.
     */
    void cancelled(EventStore.Row e, String suffix) {
        List<UUID> to = audience.recipients(e, null);
        afterCommit(e, () -> publish(CalendarNotificationTypes.CANCELLED, e, to, suffix));
    }

    /** {@code suffix}: texto que sigue a la fecha en {1} («· se repite …», «· se cancelan también …»), o nulo. */
    private void publish(String type, EventStore.Row e, List<UUID> recipients, String suffix) {
        if (recipients.isEmpty()) return;
        String when = WHEN.format(e.startsAt().atZone(ZoneId.of(e.timezone()))) + " (" + e.timezone() + ")" + (suffix == null ? "" : suffix);
        String where = "ONLINE".equals(e.locationKind()) ? "en línea" : e.locationAddress();
        String link = e.courseId() == null ? "/calendar?evento=" + e.id() : "/courses/" + e.courseId() + "?tab=calendar&evento=" + e.id();
        notifications.publish(new NotificationRequest(type, recipients, null, e.courseId(),
                List.of(NotificationRequest.clampParam(e.title()), NotificationRequest.clampParam(when), NotificationRequest.clampParam(where)), link));
    }

    /**
     * Tras el commit: un rollback no debe dejar avisos de un evento que no existe. Sin transacción, al instante. En {@code afterCommit}
     * los recursos de la transacción terminada siguen ligados a la hebra, así que el aviso va en una transacción NUEVA (como
     * MembershipEnrollmentSync): sin ella, el correo que la notificación registra para su propio afterCommit nunca se dispararía.
     * Un fallo solo se registra: el evento ya está confirmado y la petición no debe fallar por el aviso.
     */
    private void afterCommit(EventStore.Row e, Runnable r) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) { r.run(); return; }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { newTx.executeWithoutResult(st -> r.run()); }
                catch (RuntimeException ex) { log.warn("Aviso del evento {} no publicado: {}", e.id(), ex.getClass().getName()); }
            }
        });
    }
}
