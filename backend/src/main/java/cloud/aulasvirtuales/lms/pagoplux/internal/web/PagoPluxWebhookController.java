package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.WebhookService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PagoPluxWebhookController
 *
 * Webhook de PagoPlux: solo lee el cuerpo acotado y las cabeceras de credencial; toda la lógica (y los 401) vive en el servicio. Nunca
 * registra nada del cuerpo ni de las cabeceras.
 */
@RestController
public class PagoPluxWebhookController {

    private final WebhookService service;

    public PagoPluxWebhookController(WebhookService service) { this.service = service; }

    /**
     * Function: receive
     *
     * Recibe el aviso en {@code POST /api/webhooks/pagoplux} y responde con el código que decide {@link WebhookService#handle}.
     *
     * Parameters:
     *
     *    request - Petición con el cuerpo y las cabeceras de credencial.
     *
     * Returns:
     *
     *    Respuesta sin cuerpo con el código del servicio (200, 401 o 500).
     */
    @PostMapping("/api/webhooks/pagoplux")
    public ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        byte[] body = readBounded(request);
        Map<String, String> headers = new HashMap<>();
        for (String h : WebhookService.CREDENTIAL_HEADERS) headers.put(h, request.getHeader(h));
        return ResponseEntity.status(service.handle(headers, body)).build();
    }

    /**
     * Function: readBounded
     *
     * Lee a lo sumo {@code MAX_BODY + 1} bytes: {@code null} si el cuerpo es mayor que el tope.
     */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        try (InputStream in = request.getInputStream()) {
            byte[] b = in.readNBytes(WebhookService.MAX_BODY + 1);
            return b.length > WebhookService.MAX_BODY ? null : b;
        }
    }
}
