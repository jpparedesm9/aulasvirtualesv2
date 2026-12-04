package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.MediaService;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentJobStore;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import com.kiwikoders.video.Webhooks;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: VideoServiceWebhookController
 *
 * Webhook of the service, for videos and documents (one URL and one secret per project): it is only a NOTICE. The signature is
 * checked over the raw bytes (read with a 64 KB cap, never reserialised) BEFORE parsing, with the video secret and, if that one
 * does not match or is missing, with the documents one. The {@code status} of the body is never applied: the video is read again
 * through the API and a document is only marked to be checked now. An empty 401 if a header is missing, the signature or the time
 * window (±300 s) are not valid, no secret is configured or the body exceeds 64 KB; 200 otherwise, even if the video or document
 * does not exist (no oracle and no useless retries). The body, the signature and the secrets are never logged.
 */
@RestController
public class VideoServiceWebhookController {

    static final String EVENT = "X-Video-Event";
    static final String TIMESTAMP = "X-Video-Timestamp";
    static final String SIGNATURE = "X-Video-Signature";
    private static final int MAX_BODY = 64 * 1024;
    private static final Pattern VIDEO_ID = Pattern.compile("^vid_[0-9A-HJKMNP-TV-Z]{26}$");
    private static final Pattern DOCUMENT_ID = Pattern.compile("^doc_[0-9A-Za-z]{1,64}$");
    private static final Set<String> DOCUMENT_EVENTS = Set.of("document.ready", "document.failed", "document.reprocess_failed");
    private static final Pattern EVENT_NAME = Pattern.compile("^[a-z_.]{1,64}$");

    private final VideoServiceConfigProvider config;
    private final DocumentsConfigProvider documents;
    private final DocumentJobStore documentJobs;
    private final MediaService media;
    private final ObjectMapper mapper;

    public VideoServiceWebhookController(VideoServiceConfigProvider config, DocumentsConfigProvider documents,
                                         DocumentJobStore documentJobs, MediaService media, ObjectMapper mapper) {
        this.config = config;
        this.documents = documents;
        this.documentJobs = documentJobs;
        this.media = media;
        this.mapper = mapper;
    }

    @PostMapping("/api/webhooks/video-service")
    public ResponseEntity<Void> receive(HttpServletRequest request,
                                        @RequestHeader(value = EVENT, required = false) String eventHeader,
                                        @RequestHeader(value = TIMESTAMP, required = false) String timestamp,
                                        @RequestHeader(value = SIGNATURE, required = false) String signature)
            throws IOException {
        byte[] body = readBounded(request);
        if (body == null || !(signed(config.current().webhookSecret(), timestamp, body, signature)
                || signed(documents.current().webhookSecret(), timestamp, body, signature))) {
            return ResponseEntity.status(401).build();
        }
        JsonNode n;
        try {
            n = mapper.readTree(body);
        } catch (JacksonException e) {
            return ResponseEntity.ok().build();
        }
        String event = n.path("event").asString("");
        if (event.isEmpty() && eventHeader != null) event = eventHeader;
        if (DOCUMENT_EVENTS.contains(event)) {
            String documentId = n.path("document").path("id").asString("");
            // nothing is downloaded inside the request: the collection task does it
            if (DOCUMENT_ID.matcher(documentId).matches()) documentJobs.markDue(documentId);
            return ResponseEntity.ok().build();
        }
        String videoId = n.path("video").path("id").asString("");
        if (!VIDEO_ID.matcher(videoId).matches() || !EVENT_NAME.matcher(event).matches()) return ResponseEntity.ok().build();
        JsonNode arev = n.path("arev");
        media.onVideoServiceWebhook(videoId, event, arev.isIntegralNumber() && arev.canConvertToInt() ? Integer.valueOf(arev.asInt()) : null);
        return ResponseEntity.ok().build();
    }

    private static boolean signed(String secret, String timestamp, byte[] body, String signature) {
        return !secret.isEmpty() && Webhooks.verify(secret, timestamp, body, signature, Instant.now().getEpochSecond(),
                Webhooks.DEFAULT_TOLERANCE_SEC);
    }

    /** Reads at most MAX_BODY + 1 bytes (never the whole body of an attacker); null if it declares or brings more than MAX_BODY. */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }
}
