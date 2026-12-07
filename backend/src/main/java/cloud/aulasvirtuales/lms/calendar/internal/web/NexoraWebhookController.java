package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.NexoraMeetingEvents;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraWebhookParser;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraWebhookParser.Parsed;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraWebhookVerifier;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Optional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;

/**
 * Class: NexoraWebhookController
 * Nexora webhook (spec 2026-12-06 §4.4). Public: it authenticates by the {@code Nexora-Signature} HMAC, checked over the raw bytes
 * (read with a 256 KB cap, never reserialized) BEFORE parsing; only then is the institution taken from the meeting's metadata.
 * {@code 400} only when the signature is missing or wrong, the body exceeds 256 KB or is not JSON; {@code 200} for everything else,
 * also unknown types, {@code participant.*}, foreign or malformed metadata and unknown events (no oracle and no pointless retries).
 * It never logs the body, the signature or the metadata.
 */
@RestController
public class NexoraWebhookController {

    static final String SIGNATURE = "Nexora-Signature";
    private static final int MAX_BODY = 256 * 1024;

    private final NexoraWebhookVerifier verifier;
    private final NexoraWebhookParser parser;
    private final NexoraMeetingEvents meetings;

    public NexoraWebhookController(NexoraWebhookVerifier verifier, NexoraWebhookParser parser, NexoraMeetingEvents meetings) {
        this.verifier = verifier;
        this.parser = parser;
        this.meetings = meetings;
    }

    /**
     * Function: receive
     *
     * Parameters:
     * request - The raw request (the body is read here, bounded).
     * signature - Value of the {@code Nexora-Signature} header.
     *
     * Returns:
     * 400 or 200, always without a body.
     */
    @PostMapping("/api/webhooks/nexora")
    public ResponseEntity<Void> receive(HttpServletRequest request, @RequestHeader(value = SIGNATURE, required = false) String signature)
            throws IOException {
        byte[] body = readBounded(request);
        if (body == null || !verifier.verify(body, signature)) return ResponseEntity.badRequest().build();
        Optional<Parsed> parsed;
        try {
            parsed = parser.parse(body);
        } catch (JacksonException e) {
            return ResponseEntity.badRequest().build();
        }
        parsed.ifPresent(this::dispatch);
        return ResponseEntity.ok().build();
    }

    private void dispatch(Parsed p) {
        if (NexoraWebhookParser.MEETING_STARTED.equals(p.type())) {
            meetings.onStarted(p.tenantId(), p.eventId(), p.meetingRef(), p.sessionId(), p.startedAt());
        } else {
            meetings.onEnded(p.tenantId(), p.eventId(), p.meetingRef(), p.sessionId(), p.startedAt(), p.endedAt(), p.participantMinutes());
        }
    }

    /** Reads at most MAX_BODY + 1 bytes (never an attacker's whole body); null if it declares or brings more than MAX_BODY. */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }
}
