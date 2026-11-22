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
 * PagoPlux webhook: it only reads the bounded body and the credential headers; all the logic (and the 401s) lives in the service. It never
 * logs anything from the body or the headers.
 */
@RestController
public class PagoPluxWebhookController {

    private final WebhookService service;

    public PagoPluxWebhookController(WebhookService service) { this.service = service; }

    /**
     * Function: receive
     *
     * Receives the notice at {@code POST /api/webhooks/pagoplux} and answers with the code that {@link WebhookService#handle} decides.
     *
     * Parameters:
     *
     *    request - Request with the body and the credential headers.
     *
     * Returns:
     *
     *    Response without a body with the service's code (200, 401 or 500).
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
     * Reads at most {@code MAX_BODY + 1} bytes: {@code null} if the body is larger than the cap.
     */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        try (InputStream in = request.getInputStream()) {
            byte[] b = in.readNBytes(WebhookService.MAX_BODY + 1);
            return b.length > WebhookService.MAX_BODY ? null : b;
        }
    }
}
