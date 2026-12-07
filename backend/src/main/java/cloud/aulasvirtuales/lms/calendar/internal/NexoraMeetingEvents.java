package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.billing.UsageMeter;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.SessionInfo;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfig;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: NexoraMeetingEvents
 * Effect of the verified Nexora webhooks and reconciliation of the lost ones (spec 2026-12-06 §4.4 and §4.5). Delivery is at least once
 * and unordered, so:
 *
 * - Minutes are metered once per room session: {@link EventStore#recordSession} inserts the session and only the call that inserted it
 *   meters {@code ceil(participantMinutes)}. Metering does not require the event's current meeting to be the notice's: the "ended" notice
 *   of a meeting discarded after an hour change is still real usage.
 * - The "live" mark follows only the event's current meeting ({@code meeting_ref}), and neither a late start of a finished session nor a
 *   late end of an earlier session overrides a newer state (see {@link EventStore#startNexoraSession}, {@link EventStore#endNexoraSession}).
 *
 * The institution comes from the meeting's metadata; an event that does not exist in it (or an unknown institution) is ignored. It never
 * logs the notice, its metadata or the secret.
 */
@Service
public class NexoraMeetingEvents {
    private static final Logger log = LoggerFactory.getLogger(NexoraMeetingEvents.class);

    private final EventStore events;
    private final UsageMeter usage;
    private final NexoraConfigProvider config;
    private final NexoraClient client;
    private final CalendarClock clock;
    private final TransactionTemplate tx;

    NexoraMeetingEvents(EventStore events, UsageMeter usage, NexoraConfigProvider config, NexoraClient client, CalendarClock clock,
                        PlatformTransactionManager txm) {
        this.events = events; this.usage = usage; this.config = config; this.client = client; this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    /**
     * Function: onStarted
     * A room session started: the event becomes "live" if {@code meetingRef} is its current meeting.
     *
     * Parameters:
     * tenantId - Institution, from the metadata.
     * eventId - Event, from the metadata.
     * meetingRef - Nexora's meeting id of the notice.
     * sessionId - Nexora's session id.
     * startedAt - Start of the session; null means now.
     */
    public void onStarted(UUID tenantId, UUID eventId, String meetingRef, String sessionId, Instant startedAt) {
        Instant since = startedAt != null ? startedAt : clock.now();
        TenantContext.runAs(tenantId, () -> { events.startNexoraSession(eventId, meetingRef, sessionId, since); });
    }

    /**
     * Function: onEnded
     * A room session ended: it is recorded and metered once, and the event stops being "live" if {@code meetingRef} is still its meeting.
     *
     * Parameters:
     * tenantId - Institution, from the metadata.
     * eventId - Event, from the metadata.
     * meetingRef - Nexora's meeting id of the notice.
     * sessionId - Nexora's session id (the idempotency key).
     * startedAt - Start of the session, or null.
     * endedAt - End of the session, or null.
     * participantMinutes - Billed minutes of the whole room (2 decimals); zero or negative records the session and meters nothing.
     */
    public void onEnded(UUID tenantId, UUID eventId, String meetingRef, String sessionId, Instant startedAt, Instant endedAt,
                        double participantMinutes) {
        int minutes = minutes(participantMinutes);
        TenantContext.runAs(tenantId, () -> {
            Boolean inserted = tx.execute(s -> {
                if (events.find(eventId).isEmpty()) return false;   // unknown here: another institution's event, or deleted
                boolean fresh = events.recordSession(tenantId, sessionId, eventId, minutes);
                events.markHeld(eventId, startedAt != null ? startedAt : endedAt != null ? endedAt : clock.now());
                events.endNexoraSession(eventId, meetingRef, endedAt);
                return fresh;
            });
            // after the commit: a failed transaction meters nothing and Nexora's retry records it again
            if (Boolean.TRUE.equals(inserted) && minutes > 0) usage.addMeetingMinutes(tenantId, minutes);
        });
    }

    /**
     * Function: reconcile
     * Safety net for lost "ended" notices, in the current tenant (called by {@link RecordingService#sweep} inside {@code runAs}). For each
     * NEXORA event still "live" past its duration plus 2 h it asks Nexora for the meeting's sessions and meters, once, every closed
     * session not recorded yet. The live mark is cleared only when no session is still open and the mark did not change meanwhile. With
     * Nexora not configured or failing, the event stays "live" for the next pass; a failure on one event does not stop the rest.
     *
     * Parameters:
     * now - Current instant of the sweep.
     */
    public void reconcile(Instant now) {
        NexoraConfig cfg = config.current();
        if (!cfg.isConfigured()) return;
        UUID tenantId = TenantContext.require();
        for (EventStore.NexoraLive live : events.staleLiveNexora(now)) {
            try {
                boolean open = false;
                for (SessionInfo s : client.sessions(cfg, live.meetingRef())) {
                    if (s.endedAt() == null) {
                        open = true;
                        continue;
                    }
                    int minutes = (s.participantSeconds() + 59) / 60;
                    boolean fresh = Boolean.TRUE.equals(tx.execute(st -> {
                        boolean inserted = events.recordSession(tenantId, s.id(), live.eventId(), Math.max(0, minutes));
                        events.markHeld(live.eventId(), s.startedAt());
                        return inserted;
                    }));
                    if (fresh && minutes > 0) usage.addMeetingMinutes(tenantId, minutes);
                }
                if (!open) events.claimLive(live.eventId(), live.liveSince());
            } catch (RuntimeException e) {
                log.warn("No se pudo conciliar la reunión de Nexora del evento {} ({})", live.eventId(), e.getClass().getSimpleName());
            }
        }
    }

    /** {@code ceil} of the billed minutes; zero or negative meters nothing (the session is still recorded with 0). */
    private static int minutes(double participantMinutes) {
        if (!(participantMinutes > 0)) return 0;
        return (int) Math.min(Integer.MAX_VALUE, Math.ceil(participantMinutes));
    }
}
