package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitException;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: RealtimeKitMeetingBackend
 *
 * Cloudflare RealtimeKit behind {@link MeetingBackend}: the logic {@code MeetingService} always had, unchanged. The meeting id is a
 * uuid, so it is both the key and the only id (no {@code ref}); recording is supported; the meeting's {@code max_seconds} covers the
 * rest of the entry window and the token expires when the window closes.
 */
@Component
class RealtimeKitMeetingBackend implements MeetingBackend {
    private static final Logger log = LoggerFactory.getLogger(RealtimeKitMeetingBackend.class);
    /**
     * Constants: max_seconds limits
     *
     * Limits of {@code max_seconds} in RealtimeKit (spec 2026-11-03 §2.2): {@code MIN_SECONDS} and {@code MAX_SECONDS}.
     */
    private static final long MIN_SECONDS = 60, MAX_SECONDS = 86_400;

    private final RealtimeKitConfigProvider config; private final RealtimeKitClient client;

    RealtimeKitMeetingBackend(RealtimeKitConfigProvider config, RealtimeKitClient client) {
        this.config = config; this.client = client;
    }

    @Override
    public String provider() { return EventRules.REALTIMEKIT; }

    /**
     * Function: createMeeting
     *
     * Creates the RealtimeKit meeting with recording to the tenant's storage path ({@code tenantId/eventId}) and a {@code max_seconds}
     * equal to the rest of the entry window (between one minute and one day).
     */
    @Override
    public Created createMeeting(EventStore.Row event, UUID tenantId, Instant now) {
        RealtimeKitConfig cfg = config.require();
        long seconds = Math.clamp(Duration.between(now, event.meetingClosesAt()).getSeconds(), MIN_SECONDS, MAX_SECONDS);
        try {
            UUID created = client.createMeeting(cfg, new CreateMeeting(event.title(), (int) seconds, event.id().toString().replace("-", "") + "_",
                    tenantId + "/" + event.id()));
            return new Created(created, null);
        } catch (RealtimeKitException ex) {
            throw rejected(event.id(), ex);
        }
    }

    /** Function: issueToken — the host preset for whoever can edit the event, the participant preset for the rest. */
    @Override
    public String issueToken(Handle meeting, EventStore.Row event, UUID userId, String displayName, boolean host) {
        RealtimeKitConfig cfg = config.require();
        try {
            return client.addParticipant(cfg, new AddParticipant(meeting.key(), userId, displayName, null,
                    host ? cfg.presetHost() : cfg.presetParticipant(), event.meetingClosesAt()));
        } catch (RealtimeKitException ex) {
            throw rejected(event.id(), ex);
        }
    }

    /** Function: serverUrl — none: the RealtimeKit SDK knows its server. It still requires RealtimeKit configured. */
    @Override
    public String serverUrl() {
        config.require();
        return null;
    }

    @Override
    public boolean supportsRecording() { return true; }

    /**
     * Function: end
     *
     * Does nothing: a discarded RealtimeKit meeting was never ended remotely (it stops when everybody leaves or at its
     * {@code max_seconds}); kept as it was.
     */
    @Override
    public void end(Handle meeting) { }

    private static DomainException rejected(UUID eventId, RealtimeKitException ex) {
        // only the short reason and the HTTP status: the exception carries no bodies or tokens
        log.warn("RealtimeKit rechazó la entrada al evento {} ({})", eventId, ex.getMessage());
        return new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
    }
}
