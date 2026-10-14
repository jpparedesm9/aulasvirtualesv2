package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Proveedor Brevo sobre su API transaccional v3 (spec §3): cabecera {@code api-key}, sin redirecciones, límites de tiempo y de
 * tamaño de respuesta. {@code GET /account} valida la clave sin enviar nada; {@code POST /smtp/email} entrega el mensaje.
 */
@Component
public class BrevoEmailProvider implements EmailProvider {

    private static final int MAX_REASON = 200;

    private final MailProperties.Brevo props;
    private final ProviderHttp http;

    public BrevoEmailProvider(MailProperties properties, ObjectMapper mapper) {
        this.props = properties.brevo();
        this.http = new ProviderHttp("Brevo", props.connectTimeout(), mapper);
    }

    @Override
    public String id() { return MailConfig.BREVO; }

    @Override
    public void send(MailConfig config, EmailMessage message) {
        Map<String, Object> sender = new LinkedHashMap<>();
        sender.put("email", config.fromAddress());
        if (!config.fromName().isEmpty()) sender.put("name", config.fromName());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sender", sender);
        body.put("to", List.of(Map.of("email", message.to())));
        body.put("subject", message.subject());
        body.put("textContent", message.body());
        if (message.html() != null) body.put("htmlContent", message.html());
        if (!config.replyTo().isEmpty()) body.put("replyTo", Map.of("email", config.replyTo()));
        call(config, "POST", "/smtp/email", body);
    }

    @Override
    public String verify(MailConfig config) {
        JsonNode account = call(config, "GET", "/account", null);
        String name = account.path("companyName").asString("");
        if (name.isBlank()) name = account.path("email").asString("");
        return "Clave API de Brevo válida (cuenta " + name + ")";
    }

    /** Mensaje para el administrador según el HTTP de Brevo; {@code brevoMessage} (el motivo que da Brevo) solo se usa en 400. */
    static String describe(int status, String brevoMessage) {
        return switch (status) {
            case 401 -> "Brevo rechazó la clave API, o la IP del servidor no está autorizada en Brevo (Authorized IPs)";
            case 400 -> "Brevo rechazó el mensaje: " + (brevoMessage.length() > MAX_REASON ? brevoMessage.substring(0, MAX_REASON) + "…" : brevoMessage);
            case 402, 403 -> "La cuenta de Brevo no permite el envío (HTTP " + status + ")";
            case 429 -> "Brevo limitó la tasa de envíos (HTTP 429)";
            default -> "Brevo respondió HTTP " + status;
        };
    }

    /** Llama a Brevo y devuelve el JSON de la respuesta; un 2xx vacío o que no sea JSON se da por bueno (devuelve un objeto vacío). */
    private JsonNode call(MailConfig c, String method, String path, Object body) {
        URI uri = URI.create(props.apiBaseUrl().replaceAll("/+$", "") + path);
        HttpRequest.Builder b;
        try {
            b = HttpRequest.newBuilder(uri).header("api-key", c.brevoApiKey());
        } catch (IllegalArgumentException e) {
            // clave con caracteres de control o no válidos para una cabecera HTTP: mensaje fijo, nunca la clave
            throw new MailException(0, "La clave API contiene caracteres no válidos");
        }
        ProviderHttp.Response r = http.exchange(b, method, body, props.requestTimeout());
        if (!r.ok()) throw new MailException(r.status(), describe(r.status(), r.json().path("message").asString("")), r.retryAfter());
        return r.json();
    }

    @PreDestroy
    void close() {
        http.close();
    }
}
