package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.PayPalWebhookService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Solo lee el cuerpo acotado y las cabeceras de PayPal; toda la lógica (y los 401) vive en el servicio. Nunca registra nada del cuerpo. */
@RestController
public class PayPalWebhookController {

    private static final String[] HEADERS = {"PAYPAL-AUTH-ALGO", "PAYPAL-CERT-URL", "PAYPAL-TRANSMISSION-ID", "PAYPAL-TRANSMISSION-SIG", "PAYPAL-TRANSMISSION-TIME"};

    private final PayPalWebhookService service;

    public PayPalWebhookController(PayPalWebhookService service) { this.service = service; }

    @PostMapping("/api/webhooks/paypal")
    public ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        byte[] body = readBounded(request);
        Map<String, String> headers = new HashMap<>();
        for (String h : HEADERS) headers.put(h, request.getHeader(h));
        return ResponseEntity.status(service.handle(headers, body)).build();
    }

    /** Lee a lo sumo {@code MAX_BODY + 1} bytes: {@code null} si el cuerpo es mayor que el tope. */
    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        try (InputStream in = request.getInputStream()) {
            byte[] b = in.readNBytes(PayPalWebhookService.MAX_BODY + 1);
            return b.length > PayPalWebhookService.MAX_BODY ? null : b;
        }
    }
}
