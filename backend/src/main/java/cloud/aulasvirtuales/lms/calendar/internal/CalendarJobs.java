package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Recordatorio de eventos del tenant actual: los que empiezan dentro de {@code app.calendar.reminder-lead} y aún no se
 * recordaron. Cada evento va en su propia transacción y solo avisa quien gana la marca atómica ({@link EventStore#markReminded}),
 * así dos réplicas o dos pasadas no duplican el aviso. Un fallo se registra y no detiene el resto. Tras los recordatorios, la misma pasada
 * sondea las grabaciones y los «en curso» que dejaron de avisar ({@link RecordingService#sweep}).
 */
@Component
class CalendarJobs {
    private static final Logger log = LoggerFactory.getLogger(CalendarJobs.class);
    private final EventStore store; private final EventNotifier notifier; private final CalendarProperties props; private final TransactionTemplate tx;
    private final RecordingService recordings; private final Courses courses;

    CalendarJobs(EventStore store, EventNotifier notifier, CalendarProperties props, PlatformTransactionManager txm, RecordingService recordings, Courses courses) {
        this.store = store; this.notifier = notifier; this.props = props; this.tx = new TransactionTemplate(txm); this.recordings = recordings; this.courses = courses;
    }

    void tick(Instant now) {
        // dos mitades independientes: que falle una (la consulta de recordatorios o el sondeo) no priva a la otra de su pasada
        try {
            remind(now);
        } catch (RuntimeException ex) {
            log.warn("Recordatorios de eventos fallidos: {}", ex.getClass().getName());
        }
        try {
            recordings.sweep(now);
        } catch (RuntimeException ex) {
            log.warn("Sondeo de grabaciones fallido: {}", ex.getClass().getName());
        }
    }

    private void remind(Instant now) {
        List<EventStore.Row> due = tx.execute(st -> store.reminderCandidates(now, props.reminderLead()));
        // un curso de solo lectura (periodo cerrado) no avisa y su evento sigue pendiente: si se reabre dentro de la ventana, sale
        Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(EventStore.Row::courseId).filter(Objects::nonNull).collect(Collectors.toSet()));
        for (EventStore.Row e : due) {
            if (e.courseId() != null && readOnly.contains(e.courseId())) continue;
            try {
                tx.executeWithoutResult(st -> { if (store.markReminded(e.id(), now)) notifier.reminder(e); });
            } catch (RuntimeException ex) {
                log.warn("Recordatorio de evento fallido ({}): {}", e.id(), ex.getClass().getName());
            }
        }
    }
}
