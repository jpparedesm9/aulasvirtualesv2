package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitException;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitProperties;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MeetingService
 *
 * Entry to an event's meeting (spec 2026-11-03 §4.3). No enclosing transaction, like {@code createRemoteUpload}: the only
 * transaction is the meeting creator's, which locks the event row while it calls RealtimeKit (see
 * {@link #ensureMeeting}); whoever waits for another to create it holds no connection. The participant's token travels only in the
 * response: it is neither stored nor written to any log (nor is RealtimeKit's response).
 */
@Service
public class MeetingService {
    private static final Logger log = LoggerFactory.getLogger(MeetingService.class);
    /**
     * Constants: max_seconds limits
     *
     * Limits of {@code max_seconds} in RealtimeKit (spec §2.2): {@code MIN_SECONDS} and {@code MAX_SECONDS}.
     */
    private static final long MIN_SECONDS = 60, MAX_SECONDS = 86_400;
    private static final long BUSY_RETRY_MILLIS = 200;

    /**
     * Class: MeetingJoin
     *
     * Entry credentials. {@code role}: {@code HOST} or {@code PARTICIPANT}. {@code expiresAt}: end of the entry window,
     * when the token expires. {@code toString} hides the token.
     */
    public record MeetingJoin(String token, String role, Instant expiresAt, String title, boolean recordingAllowed) {
        /** Spring MVC writes the returned value to the log (DEBUG): the token must not appear in the log text. */
        @Override
        public String toString() { return "MeetingJoin[token=****, role=" + role + ", expiresAt=" + expiresAt + ", title=" + title + ", recordingAllowed=" + recordingAllowed + "]"; }
    }

    private final EventService events; private final EventAccess access; private final EventStore store; private final Materials materials;
    private final RealtimeKitConfigProvider config; private final RealtimeKitClient client; private final UserAccounts users;
    private final CalendarClock clock; private final TransactionTemplate tx; private final RealtimeKitProperties props;
    private final Entitlements entitlements; private final ApplicationEventPublisher publisher;

    MeetingService(EventService events, EventAccess access, EventStore store, Materials materials, RealtimeKitConfigProvider config,
                   RealtimeKitClient client, UserAccounts users, CalendarClock clock, PlatformTransactionManager txm,
                   RealtimeKitProperties props, Entitlements entitlements, ApplicationEventPublisher publisher) {
        this.events = events; this.access = access; this.store = store; this.materials = materials; this.config = config;
        this.client = client; this.users = users; this.clock = clock; this.entitlements = entitlements;
        this.tx = new TransactionTemplate(txm); this.props = props; this.publisher = publisher;
    }

    /**
     * Function: join
     *
     * Records the current person's entry to the event's meeting and returns the RealtimeKit participant token.
     *
     * Order of the checks: the event must be visible to the caller and have an online meeting (otherwise
     * MEETING_NOT_AVAILABLE); the meetings module must be enabled (MEETINGS_NOT_ENABLED); there must be monthly minutes
     * quota left (it only cuts if quotas are enforced); and the time must be inside the entry window (MEETING_CLOSED with
     * {@code opensAt} and {@code closesAt}). Whoever can edit the event enters with the host preset; the rest, as participants.
     * The meeting is created on the first entry ({@link #ensureMeeting}). Every entry, also a re-entry, is recorded to measure
     * minutes per participant and the certificate's attendance, and for course events it publishes {@link MeetingJoined}.
     *
     * No enclosing transaction ({@code NOT_SUPPORTED}).
     *
     * Parameters:
     *
     *    eventId - Event with an online meeting.
     *
     * Returns:
     *
     *    Token, role, end of the window, title and whether the plan allows recording.
     *
     * Throws:
     *
     *    DomainException MEETING_PROVIDER_ERROR if RealtimeKit rejects the entry.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public MeetingJoin join(UUID eventId) {
        EventStore.Row e = events.require(eventId, access.viewer());
        if (e.meetingProvider() == null) throw new DomainException(ErrorCode.MEETING_NOT_AVAILABLE);
        if (!materials.meetingsEnabled()) throw new DomainException(ErrorCode.MEETINGS_NOT_ENABLED);
        entitlements.requireMeetingMinutes();   // monthly minutes quota (ADR-0101); it only cuts if quotas are enforced
        RealtimeKitConfig cfg = config.require();
        Instant now = clock.now(), opens = e.meetingOpensAt(), closes = e.meetingClosesAt();
        if (now.isBefore(opens) || now.isAfter(closes)) {
            throw new DomainException(ErrorCode.MEETING_CLOSED).withProperty("opensAt", opens).withProperty("closesAt", closes);
        }
        boolean host = access.canEdit(e);
        UUID userId = access.currentUser();
        try {
            UUID meetingId = e.meetingId() != null ? e.meetingId() : ensureMeeting(cfg, eventId, now);
            String token = client.addParticipant(cfg, new AddParticipant(meetingId, userId, displayName(userId), null,
                    host ? cfg.presetHost() : cfg.presetParticipant(), closes));
            // to measure minutes × participants at the end (ADR-0101) and the certificate's attendance (per event, spec track C §4.2)
            store.recordJoin(TenantContext.require(), eventId, meetingId, userId);
            // an act by the person in a course event (certificate: attendance); no enclosing transaction, the listener opens its own
            if (e.courseId() != null) publisher.publishEvent(new MeetingJoined(eventId, e.courseId(), userId));
            log.info("Entrada a la reunión del evento {} (usuario {}, rol {})", eventId, userId, host ? "HOST" : "PARTICIPANT");
            return new MeetingJoin(token, host ? "HOST" : "PARTICIPANT", closes, e.title(), entitlements.recordingAllowed(TenantContext.require()));
        } catch (RealtimeKitException ex) {
            // only the short reason and the HTTP status: the exception carries no bodies or tokens
            log.warn("RealtimeKit rechazó la entrada al evento {} ({})", eventId, ex.getMessage());
            throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
        }
    }

    /**
     * Function: ensureMeeting
     *
     * Returns the event's meeting, creating it if it does not exist yet. Only ONE entry creates it: the one that manages to lock the event row
     * ({@code FOR UPDATE SKIP LOCKED}) and calls RealtimeKit with that transaction open (deliberate: the lock is what guarantees a single
     * meeting, and only the creator holds a pool connection during the REST call, bounded by the client's timeouts). The others see
     * the row busy, do NOT wait inside the database and sleep outside any transaction until the {@code meeting_id} appears
     * (or the deadline expires: {@code requestTimeout + 5 s}, 502). If creation fails it is rolled back and no {@code meeting_id} is left.
     * Accepted: if RealtimeKit did manage to create the meeting but the commit or {@code setMeeting} fails (or the client times out after
     * RealtimeKit created it), the meeting is orphaned and the next entry creates another; the cost is bounded by {@code max_seconds}
     * (recording does not start by itself).
     */
    private UUID ensureMeeting(RealtimeKitConfig cfg, UUID id, Instant now) {
        UUID tenantId = TenantContext.require();
        long deadline = System.nanoTime() + props.requestTimeout().plusSeconds(5).toNanos();
        while (true) {
            EventStore.Row current = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (current.meetingId() != null) return current.meetingId();
            UUID meetingId = tx.execute(s -> {
                Optional<EventStore.Row> locked = store.tryLockForMeeting(id);
                if (locked.isEmpty()) return null;   // busy with another creator (or deleted: the next find tells them apart)
                EventStore.Row row = locked.get();
                if (row.meetingId() != null) return row.meetingId();
                long seconds = Math.clamp(Duration.between(now, row.meetingClosesAt()).getSeconds(), MIN_SECONDS, MAX_SECONDS);
                UUID created = client.createMeeting(cfg, new CreateMeeting(row.title(), (int) seconds, id.toString().replace("-", "") + "_",
                        tenantId + "/" + id));
                store.setMeeting(id, created);
                return created;
            });
            if (meetingId != null) return meetingId;
            if (System.nanoTime() - deadline >= 0) throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
            try {
                Thread.sleep(BUSY_RETRY_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
            }
        }
    }

    private String displayName(UUID userId) {
        String name = users.findById(userId).map(UserAccount::displayName).orElse("");
        return name.isBlank() ? "Participante" : name;
    }
}
