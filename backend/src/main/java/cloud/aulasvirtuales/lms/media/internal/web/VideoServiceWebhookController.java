package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.MediaService;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceSignatures;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Webhook del servicio de vídeo (spec VIDEO_SERVICE §2.7/§3.4): solo un AVISO. La firma se verifica sobre los bytes crudos (leídos con
 * tope de 64 KB, nunca reserializados) ANTES de parsear; el {@code status} del cuerpo nunca se aplica: se relee el vídeo por API.
 * 401 vacío si falta una cabecera, la firma o la ventana (±300 s) no valen, el secreto no está configurado o el cuerpo supera 64 KB;
 * 200 en todo lo demás, aunque el vídeo no exista (sin oráculo y sin reintentos en vano). Nunca se registra el cuerpo, la firma ni el
 * secreto.
 */
@RestController
public class VideoServiceWebhookController {

    static final String EVENT = "X-Video-Event";
    static final String TIMESTAMP = "X-Video-Timestamp";
    static final String SIGNATURE = "X-Video-Signature";
    private static final int MAX_BODY = 64 * 1024;
    private static final Pattern VIDEO_ID = Pattern.compile("^vid_[0-9A-HJKMNP-TV-Z]{26}$");
    private static final Pattern EVENT_NAME = Pattern.compile("^[a-z_.]{1,64}$");

    private final VideoServiceConfigProvider config;
    private final MediaService media;
    private final ObjectMapper mapper;

    public VideoServiceWebhookController(VideoServiceConfigProvider config, MediaService media, ObjectMapper mapper) {
        this.config = config;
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
        if (body == null || !VideoServiceSignatures.verifyWebhook(config.current().webhookSecret(), timestamp, body, signature,
                Instant.now().getEpochSecond(), VideoServiceSignatures.DEFAULT_TOLERANCE_SEC)) {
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
        String videoId = n.path("video").path("id").asString("");
        if (!VIDEO_ID.matcher(videoId).matches() || !EVENT_NAME.matcher(event).matches()) return ResponseEntity.ok().build();
        JsonNode arev = n.path("arev");
        media.onVideoServiceWebhook(videoId, event, arev.isIntegralNumber() && arev.canConvertToInt() ? Integer.valueOf(arev.asInt()) : null);
        return ResponseEntity.ok().build();
    }

    /** Lee como mucho MAX_BODY + 1 bytes (nunca el cuerpo entero de un atacante); null si declara o trae más de MAX_BODY. */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }
}
