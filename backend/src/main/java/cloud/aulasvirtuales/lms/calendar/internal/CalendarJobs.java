package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraSecretRefresher;
import cloud.aulasvirtuales.lms.catalog.Courses;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: CalendarJobs
 * Periodic pass of the calendar for the current tenant. It reminds the events that start within {@code app.calendar.reminder-lead} and
 * were not reminded yet: each event runs in its own transaction and only the winner of the atomic mark ({@link EventStore#markReminded})
 * notifies, so two replicas or two passes never duplicate the notice. A failure is logged and does not stop the rest. After the reminders
 * the same pass polls the recordings and the "in progress" meetings that stopped reporting ({@link RecordingService#sweep}) and, at most
 * every 10 minutes for the whole platform (not per tenant), collects the Nexora webhook secret in case it was rotated
 * ({@link NexoraSecretRefresher#refresh}).
 */
@Component
class CalendarJobs {
    private static final Logger log = LoggerFactory.getLogger(CalendarJobs.class);
    private static final Duration NEXORA_REFRESH_EVERY = Duration.ofMinutes(10);
    private final EventStore store; private final EventNotifier notifier; private final CalendarProperties props; private final TransactionTemplate tx;
    private final RecordingService recordings; private final Courses courses; private final NexoraSecretRefresher nexoraSecret;
    /** Platform-wide: the Nexora settings are not per institution, so one pass per window serves every tenant of the tick. */
    private final AtomicReference<Instant> lastNexoraRefresh = new AtomicReference<>();

    CalendarJobs(EventStore store, EventNotifier notifier, CalendarProperties props, PlatformTransactionManager txm, RecordingService recordings, Courses courses,
                 NexoraSecretRefresher nexoraSecret) {
        this.store = store; this.notifier = notifier; this.props = props; this.tx = new TransactionTemplate(txm); this.recordings = recordings; this.courses = courses;
        this.nexoraSecret = nexoraSecret;
    }

    void tick(Instant now) {
        // independent halves: if one fails (the reminders query or the sweep) the other still gets its pass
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
        try {
            refreshNexoraSecret(now);
        } catch (RuntimeException ex) {
            log.warn("Revisión del secreto de Nexora fallida: {}", ex.getClass().getName());
        }
    }

    /** At most once per {@link #NEXORA_REFRESH_EVERY}: the window starts when the call is made, so a failure waits too (Nexora limits "connect" calls). */
    private void refreshNexoraSecret(Instant now) {
        Instant last = lastNexoraRefresh.get();
        if (last != null && Duration.between(last, now).compareTo(NEXORA_REFRESH_EVERY) < 0) return;
        if (lastNexoraRefresh.compareAndSet(last, now)) nexoraSecret.refresh();
    }

    private void remind(Instant now) {
        List<EventStore.Row> due = tx.execute(st -> store.reminderCandidates(now, props.reminderLead()));
        // a read-only course (closed term) sends no reminder and its event stays pending: if it reopens within the window, the reminder goes out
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
