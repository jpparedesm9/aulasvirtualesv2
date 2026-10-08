package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.BunnyConfig;
import cloud.aulasvirtuales.lms.media.internal.BunnyConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.BunnyWebhookVerifier;
import cloud.aulasvirtuales.lms.media.internal.MediaService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Webhook de Bunny Stream: solo un AVISO. Se firma el cuerpo tal cual llegó (bytes leídos con tope, nunca reserializados), se
 * ignora el campo Status (sus códigos no coinciden con los de la API) y se relee el vídeo por API. Responde 200 aunque el vídeo
 * no exista o sea de otra biblioteca (sin oráculo y sin reintentos en vano); 401 vacío si la firma no es válida, falta, la clave
 * de solo lectura no está configurada o el cuerpo supera 16 KB. Nunca se registra el cuerpo, la firma ni la clave.
 */
@RestController
public class BunnyWebhookController {

    private static final int MAX_BODY = 16 * 1024;
    private static final Pattern GUID = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final BunnyConfigProvider config;
    private final MediaService media;
    private final ObjectMapper mapper;

    public BunnyWebhookController(BunnyConfigProvider config, MediaService media, ObjectMapper mapper) {
        this.config = config;
        this.media = media;
        this.mapper = mapper;
    }

    @PostMapping("/api/webhooks/bunny-stream")
    public ResponseEntity<Void> receive(HttpServletRequest request,
                                        @RequestHeader(value = BunnyWebhookVerifier.SIGNATURE, required = false) String signature,
                                        @RequestHeader(value = BunnyWebhookVerifier.VERSION, required = false) String version,
                                        @RequestHeader(value = BunnyWebhookVerifier.ALGORITHM, required = false) String algorithm)
            throws IOException {
        byte[] body = readBounded(request);
        BunnyConfig c = config.current();
        if (body == null || !BunnyWebhookVerifier.verify(c.readonlyKey(), body, signature, version, algorithm)) {
            return ResponseEntity.status(401).build();
        }
        JsonNode n;
        try {
            n = mapper.readTree(body);
        } catch (JacksonException e) {
            return ResponseEntity.ok().build();
        }
        String guid = n.path("VideoGuid").asString("");               // Bunny guarda y devuelve los GUID en minúsculas
        String library = n.path("VideoLibraryId").asString("");
        if (GUID.matcher(guid).matches() && library.equals(c.libraryId())) media.onBunnyWebhook(guid.toLowerCase(Locale.ROOT));
        return ResponseEntity.ok().build();
    }

    /** Lee como mucho MAX_BODY + 1 bytes (nunca el cuerpo entero de un atacante); null si declara o trae más de MAX_BODY. */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }
}
