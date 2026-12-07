package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.billing.UsageMeter;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.SessionInfo;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfig;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: NexoraMeetingEvents
 * Effect of the verified Nexora webhooks and reconciliation with Nexora's sessions (spec 2026-12-06 §4.4 and §4.5). Delivery is at least
 * once and unordered, so:
 *
 * - Minutes are metered once per room session: {@link EventStore#recordSession} inserts the session and, in the SAME transaction, the
 *   call that inserted it meters {@code ceil(participantMinutes)} ({@link UsageMeter#addMeetingMinutesInTransaction}). A metering
 *   failure rolls the session row back, so the webhook answers 5xx and Nexora's retry (or the next sweep) meters it again, once. The
 *   usage row is locked last. Metering does not require the event's current meeting to be the notice's: the "ended" notice of a meeting
 *   discarded after an hour change is still real usage.
 * - The "live" mark follows only the event's current meeting ({@code meeting_ref}), and neither a late start of a finished session nor a
 *   late end of an earlier session overrides a newer state (see {@link EventStore#startNexoraSession}, {@link EventStore#endNexoraSession}).
 *
 * The institution comes from the meeting's metadata (signed with our secret, so trusted). An unknown institution is ignored. A
 * {@code meeting.ended} for an event that does not exist in that institution (deleted, typically) is still metered to it, with the
 * session stored without an event: those minutes were spent at Nexora. It never logs the notice, its metadata or the secret.
 */
@Service
public class NexoraMeetingEvents {
    private static final Logger log = LoggerFactory.getLogger(NexoraMeetingEvents.class);

    private final EventStore events;
    private final UsageMeter usage;
    private final NexoraConfigProvider config;
    private final NexoraClient client;
    private final CalendarClock clock;
    private final TenantLookup tenants;
    private final TransactionTemplate tx;

    NexoraMeetingEvents(EventStore events, UsageMeter usage, NexoraConfigProvider config, NexoraClient client, CalendarClock clock,
                        TenantLookup tenants, PlatformTransactionManager txm) {
        this.events = events; this.usage = usage; this.config = config; this.client = client; this.clock = clock; this.tenants = tenants;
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
     * A room session ended: it is recorded and metered once, in one transaction, and the event stops being "live" if {@code meetingRef}
     * is still its meeting. An event unknown in the institution is metered all the same (session without event).
     *
     * Parameters:
     * tenantId - Institution, from the metadata; an unknown one is ignored.
     * eventId - Event, from the metadata.
     * meetingRef - Nexora's meeting id of the notice.
     * sessionId - Nexora's session id (the idempotency key).
     * startedAt - Start of the session, or null.
     * endedAt - End of the session, or null.
     * participantMinutes - Billed minutes of the whole room (2 decimals); zero or negative records the session and meters nothing.
     *
     * Throws:
     * Any database or metering failure (nothing is kept: the webhook answers 5xx and Nexora retries).
     */
    public void onEnded(UUID tenantId, UUID eventId, String meetingRef, String sessionId, Instant startedAt, Instant endedAt,
                        double participantMinutes) {
        if (tenants.byId(tenantId).isEmpty()) return;   // not one of our institutions (or deleted): nobody to bill
        int minutes = minutes(participantMinutes);
        TenantContext.runAs(tenantId, () -> {
            tx.executeWithoutResult(s -> {
                boolean known = events.find(eventId).isPresent();   // false: deleted, or not this institution's event
                boolean fresh = events.recordSession(tenantId, sessionId, known ? eventId : null, minutes);
                if (known) {
                    events.markHeld(eventId, startedAt != null ? startedAt : endedAt != null ? endedAt : clock.now());
                    events.endNexoraSession(eventId, meetingRef, endedAt);
                }
                // last: the usage row's lock; a failure here rolls the session back
                if (fresh && minutes > 0) usage.addMeetingMinutesInTransaction(tenantId, minutes);
            });
        });
    }

    /**
     * Function: reconcile
     * Reconciliation with Nexora's sessions, in the current tenant (called by {@link RecordingService#sweep} inside {@code runAs}), so
     * metering never depends on the webhooks. For each meeting listed by {@link EventStore#nexoraToReconcile} (window closed and not
     * reconciled yet, or still "live" past its duration plus 2 h) it asks Nexora for the meeting's sessions and records and meters, once
     * and in one transaction per session, every closed session not recorded yet. When no session is still open the live mark (if any,
     * and unchanged) is cleared and the meeting is stamped reconciled, so it costs one Nexora call per meeting. With Nexora not
     * configured (only the key is needed, not the webhook) or failing, or a metering failure, nothing is stamped and the next pass
     * retries; a failure on one meeting does not stop the rest. Only the class of the error is logged.
     *
     * Parameters:
     * now - Current instant of the sweep.
     */
    public void reconcile(Instant now) {
        NexoraConfig cfg = config.current();
        if (!cfg.isConfigured()) return;
        UUID tenantId = TenantContext.require();
        for (EventStore.NexoraLive m : events.nexoraToReconcile(now)) {
            try {
                boolean open = false;
                for (SessionInfo s : client.sessions(cfg, m.meetingRef())) {
                    if (s.endedAt() == null) {
                        open = true;
                        continue;
                    }
                    int minutes = Math.max(0, (s.participantSeconds() + 59) / 60);
                    tx.executeWithoutResult(st -> {
                        boolean known = events.find(m.eventId()).isPresent();   // false: deleted since it was listed
                        boolean fresh = events.recordSession(tenantId, s.id(), known ? m.eventId() : null, minutes);
                        if (known) events.markHeld(m.eventId(), s.startedAt());
                        if (fresh && minutes > 0) usage.addMeetingMinutesInTransaction(tenantId, minutes);
                    });
                }
                if (open) continue;
                if (m.liveSince() != null) events.claimLive(m.eventId(), m.liveSince());
                events.markReconciled(m.eventId(), m.meetingRef());
            } catch (RuntimeException e) {
                log.warn("No se pudo conciliar la reunión de Nexora del evento {} ({})", m.eventId(), e.getClass().getSimpleName());
            }
        }
    }

    /** {@code ceil} of the billed minutes; zero or negative meters nothing (the session is still recorded with 0). */
    private static int minutes(double participantMinutes) {
        if (!(participantMinutes > 0)) return 0;
        return (int) Math.min(Integer.MAX_VALUE, Math.ceil(participantMinutes));
    }
}
