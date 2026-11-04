package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.RecordingService;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingService.StatusPayload;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitWebhookVerifier;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RecordingPayloadParser;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RecordingPayloadParser.Parsed;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Optional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;

/**
 * Webhook de Cloudflare RealtimeKit (spec 2026-11-03 §2.5/§5.1). La firma {@code rtk-signature} se verifica sobre los bytes crudos
 * (leídos con tope de 256 KB, nunca reserializados) ANTES de parsear. {@code 400} solo si la firma no vale, falta, el cuerpo supera 256 KB
 * o no es JSON; {@code 200} en todo lo demás, también para reuniones desconocidas y eventos que no se usan (sin oráculo y sin
 * reintentos en vano). Nunca se registra el cuerpo ni la firma.
 */
@RestController
public class RealtimeKitWebhookController {

    static final String SIGNATURE = "rtk-signature";
    private static final int MAX_BODY = 256 * 1024;

    private final RealtimeKitWebhookVerifier verifier;
    private final RecordingPayloadParser parser;
    private final RecordingService recordings;

    public RealtimeKitWebhookController(RealtimeKitWebhookVerifier verifier, RecordingPayloadParser parser, RecordingService recordings) {
        this.verifier = verifier;
        this.parser = parser;
        this.recordings = recordings;
    }

    @PostMapping("/api/webhooks/realtimekit")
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
        switch (p.event()) {
            case RecordingPayloadParser.MEETING_STARTED -> recordings.onMeetingStarted(p.meetingId());
            case RecordingPayloadParser.MEETING_ENDED -> recordings.onMeetingEnded(p.meetingId());
            case RecordingPayloadParser.RECORDING_STATUS_UPDATE -> {
                Parsed.Recording r = p.recording();
                recordings.onStatusUpdate(p.meetingId(), new StatusPayload(r.id(), r.status(), r.sessionId(), r.outputFileName(), r.fileSize(),
                        r.durationSeconds(), r.startedTime(), r.stoppedTime(), r.downloadUrl(), r.downloadUrlExpiry()));
            }
            default -> { /* el analizador solo deja pasar los tres anteriores */ }
        }
    }

    /** Lee como mucho MAX_BODY + 1 bytes (nunca el cuerpo entero de un atacante); null si declara o trae más de MAX_BODY. */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }
}
