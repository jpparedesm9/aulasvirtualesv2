package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.calendar.internal.MeetingBackend.Created;
import cloud.aulasvirtuales.lms.calendar.internal.MeetingBackend.Handle;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraProperties;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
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
 * Entry to an event's meeting (spec 2026-11-03 §4.3; Nexora: spec 2026-12-06 §4.3). The provider is chosen by the event's
 * {@code meeting_provider} among the {@link MeetingBackend}s (RealtimeKit, Nexora); the checks, the entry window, the single meeting
 * per event and the recorded entry are the same for both. No enclosing transaction, like {@code createRemoteUpload}: the only
 * transaction is the meeting creator's, which locks the event row while it calls the provider (see {@link #ensureMeeting}); whoever
 * waits for another to create it holds no connection. The participant's token travels only in the response: it is neither stored nor
 * written to any log (nor is the provider's response).
 */
@Service
public class MeetingService {
    private static final Logger log = LoggerFactory.getLogger(MeetingService.class);
    private static final long BUSY_RETRY_MILLIS = 200;

    /**
     * Class: MeetingJoin
     *
     * Entry credentials. {@code role}: {@code HOST} or {@code PARTICIPANT}. {@code expiresAt}: end of the entry window, when the token
     * expires. {@code recordingAllowed}: the plan allows it and the provider records (never with Nexora). {@code provider}:
     * {@code REALTIMEKIT} or {@code NEXORA}. {@code serverUrl}: Nexora's base URL (the browser loads the room from it); null for
     * RealtimeKit. {@code toString} hides the token.
     */
    public record MeetingJoin(String token, String role, Instant expiresAt, String title, boolean recordingAllowed, String provider,
                              String serverUrl) {
        /** Spring MVC writes the returned value to the log (DEBUG): the token must not appear in the log text. */
        @Override
        public String toString() {
            return "MeetingJoin[token=****, role=" + role + ", expiresAt=" + expiresAt + ", title=" + title + ", recordingAllowed="
                    + recordingAllowed + ", provider=" + provider + ", serverUrl=" + serverUrl + "]";
        }
    }

    private final EventService events; private final EventAccess access; private final EventStore store; private final Materials materials;
    private final Map<String, MeetingBackend> backends; private final UserAccounts users;
    private final CalendarClock clock; private final TransactionTemplate tx; private final RealtimeKitProperties rtkProps;
    private final NexoraProperties nexoraProps; private final Entitlements entitlements; private final ApplicationEventPublisher publisher;

    MeetingService(EventService events, EventAccess access, EventStore store, Materials materials, List<MeetingBackend> backends,
                   UserAccounts users, CalendarClock clock, PlatformTransactionManager txm, RealtimeKitProperties rtkProps,
                   NexoraProperties nexoraProps, Entitlements entitlements, ApplicationEventPublisher publisher) {
        this.events = events; this.access = access; this.store = store; this.materials = materials;
        this.backends = backends.stream().collect(Collectors.toUnmodifiableMap(MeetingBackend::provider, Function.identity()));
        this.users = users; this.clock = clock; this.entitlements = entitlements;
        this.tx = new TransactionTemplate(txm); this.rtkProps = rtkProps; this.nexoraProps = nexoraProps; this.publisher = publisher;
    }

    /**
     * Function: join
     *
     * Records the current person's entry to the event's meeting and returns the provider's participant token.
     *
     * Order of the checks: the event must be visible to the caller and have an online meeting (otherwise
     * MEETING_NOT_AVAILABLE); the meetings module must be enabled (MEETINGS_NOT_ENABLED); there must be monthly minutes
     * quota left (it only cuts if quotas are enforced); the event's provider must be configured (MEETINGS_NOT_CONFIGURED); and the
     * time must be inside the entry window (MEETING_CLOSED with {@code opensAt} and {@code closesAt}). Whoever can edit the event
     * enters as host; the rest, as participants. The meeting is created on the first entry ({@link #ensureMeeting}). Every entry, also
     * a re-entry, is recorded (under the meeting's key: the event's own id for Nexora) to measure minutes per participant and the
     * certificate's attendance, and for course events it publishes {@link MeetingJoined}.
     *
     * No enclosing transaction ({@code NOT_SUPPORTED}).
     *
     * Parameters:
     *
     *    eventId - Event with an online meeting.
     *
     * Returns:
     *
     *    Token, role, end of the window, title, whether recording is allowed, the provider and its server URL.
     *
     * Throws:
     *
     *    DomainException MEETING_PROVIDER_ERROR if the provider rejects the entry; with Nexora also MEETING_SERVICE_SUSPENDED,
     *    MEETING_SERVICE_DISABLED or MEETING_SERVICE_BUDGET_EXCEEDED.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public MeetingJoin join(UUID eventId) {
        EventStore.Row e = events.require(eventId, access.viewer());
        if (e.meetingProvider() == null) throw new DomainException(ErrorCode.MEETING_NOT_AVAILABLE);
        if (!materials.meetingsEnabled()) throw new DomainException(ErrorCode.MEETINGS_NOT_ENABLED);
        entitlements.requireMeetingMinutes();   // monthly minutes quota (ADR-0101); it only cuts if quotas are enforced
        MeetingBackend backend = backend(e.meetingProvider());
        String serverUrl = backend.serverUrl();   // MEETINGS_NOT_CONFIGURED before the window check, as always
        Instant now = clock.now(), opens = e.meetingOpensAt(), closes = e.meetingClosesAt();
        if (now.isBefore(opens) || now.isAfter(closes)) {
            throw new DomainException(ErrorCode.MEETING_CLOSED).withProperty("opensAt", opens).withProperty("closesAt", closes);
        }
        boolean host = access.canEdit(e);
        UUID userId = access.currentUser();
        Handle meeting = e.meetingId() != null ? handle(e) : ensureMeeting(backend, eventId, now);
        String token = backend.issueToken(meeting, e, userId, displayName(userId), host);
        // to measure minutes × participants at the end (ADR-0101) and the certificate's attendance (per event, spec track C §4.2)
        store.recordJoin(TenantContext.require(), eventId, meeting.key(), userId);
        // an act by the person in a course event (certificate: attendance); no enclosing transaction, the listener opens its own
        if (e.courseId() != null) publisher.publishEvent(new MeetingJoined(eventId, e.courseId(), userId));
        log.info("Entrada a la reunión del evento {} (usuario {}, rol {}, proveedor {})", eventId, userId, host ? "HOST" : "PARTICIPANT",
                backend.provider());
        boolean recording = backend.supportsRecording() && entitlements.recordingAllowed(TenantContext.require());
        return new MeetingJoin(token, host ? "HOST" : "PARTICIPANT", closes, e.title(), recording, backend.provider(), serverUrl);
    }

    /** The backend of the event's provider; a provider without one (cannot happen: CHECK on the column) is MEETING_NOT_AVAILABLE. */
    private MeetingBackend backend(String provider) {
        MeetingBackend b = backends.get(provider);
        if (b == null) throw new DomainException(ErrorCode.MEETING_NOT_AVAILABLE);
        return b;
    }

    /** The existing meeting of {@code row}: its key and, for Nexora only, the reference stored with it (other providers have none). */
    private Handle handle(EventStore.Row row) {
        String ref = EventRules.NEXORA.equals(row.meetingProvider()) ? store.meetingRef(row.id()).orElse(null) : null;
        return new Handle(row.meetingId(), ref);
    }

    /**
     * Function: ensureMeeting
     *
     * Returns the event's meeting, creating it if it does not exist yet. Only ONE entry creates it: the one that manages to lock the event row
     * ({@code FOR UPDATE SKIP LOCKED}) and calls the provider with that transaction open (deliberate: the lock is what guarantees a single
     * meeting, and only the creator holds a pool connection during the REST call, bounded by the client's timeouts). The key
     * ({@code meeting_id}) and, for Nexora, the reference ({@code meeting_ref}) are stored in that same transaction, so whoever sees the
     * key also sees the reference. The others see the row busy, do NOT wait inside the database and sleep outside any transaction until
     * the {@code meeting_id} appears (or the deadline expires: the provider's {@code requestTimeout + 5 s}, 502). If creation fails it is
     * rolled back and no {@code meeting_id} is left. If the event's provider changed since it was read, nothing is created
     * (MEETING_NOT_AVAILABLE; the next entry uses the new provider). Accepted: if the provider did manage to create the meeting but the
     * commit fails (or the client times out after the provider created it), the meeting is orphaned and the next entry creates another;
     * with RealtimeKit the cost is bounded by {@code max_seconds} (recording does not start by itself).
     */
    private Handle ensureMeeting(MeetingBackend backend, UUID id, Instant now) {
        UUID tenantId = TenantContext.require();
        Duration timeout = EventRules.NEXORA.equals(backend.provider()) ? nexoraProps.requestTimeout() : rtkProps.requestTimeout();
        long deadline = System.nanoTime() + timeout.plusSeconds(5).toNanos();
        while (true) {
            EventStore.Row current = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (current.meetingId() != null) return handle(current);
            Handle meeting = tx.execute(s -> {
                Optional<EventStore.Row> locked = store.tryLockForMeeting(id);
                if (locked.isEmpty()) return null;   // busy with another creator (or deleted: the next find tells them apart)
                EventStore.Row row = locked.get();
                if (row.meetingId() != null) return handle(row);
                if (!backend.provider().equals(row.meetingProvider())) throw new DomainException(ErrorCode.MEETING_NOT_AVAILABLE);
                Created created = backend.createMeeting(row, tenantId, now);
                store.setMeeting(id, created.key());
                if (created.ref() != null) store.setMeetingRef(id, created.ref());
                return new Handle(created.key(), created.ref());
            });
            if (meeting != null) return meeting;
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
