package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Brevo (antes Sendinblue) por su API transaccional v3: {@code POST /smtp/email} con la cabecera {@code api-key}. Sin
 * redirecciones, con límites de tiempo y de tamaño de respuesta. «Probar conexión» usa {@code GET /account}, que valida la
 * clave sin enviar nada.
 */
@Component
public class BrevoEmailProvider implements EmailProvider {

    private static final int MAX_BODY = 64 * 1024;

    private final MailProperties.Brevo props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public BrevoEmailProvider(MailProperties props, ObjectMapper mapper) {
        this.props = props.brevo();
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(this.props.connectTimeout()).build();
    }

    @Override
    public String id() { return MailConfig.BREVO; }

    @Override
    public void send(MailConfig c, EmailMessage m) {
        Map<String, Object> sender = new LinkedHashMap<>();
        sender.put("email", c.fromAddress());
        if (c.fromName() != null && !c.fromName().isBlank()) sender.put("name", c.fromName());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sender", sender);
        body.put("to", List.of(Map.of("email", m.to())));
        body.put("subject", m.subject());
        body.put("textContent", m.body());
        if (c.replyTo() != null && !c.replyTo().isBlank()) body.put("replyTo", Map.of("email", c.replyTo()));
        call(c, "POST", "/smtp/email", body);
    }

    @Override
    public String verify(MailConfig c) {
        JsonNode account = call(c, "GET", "/account", null);
        String company = account.path("companyName").asString("");
        String email = account.path("email").asString("");
        String who = !company.isBlank() ? company : email;
        return who.isBlank() ? "Clave API de Brevo válida" : "Clave API de Brevo válida (cuenta " + who + ")";
    }

    private JsonNode call(MailConfig c, String method, String path, Object body) {
        if (c.brevoApiKey() == null || c.brevoApiKey().isBlank()) throw new MailException(0, "Falta la clave API de Brevo");
        URI uri = URI.create(props.apiBaseUrl().replaceAll("/+$", "") + path);
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout())
                .header("api-key", c.brevoApiKey()).header("Accept", "application/json");
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8));
        }
        HttpResponse<InputStream> res;
        try {
            res = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException e) {
            throw new MailException(0, "Brevo no respondió a tiempo", e);
        } catch (IOException e) {
            throw new MailException(0, "No se pudo conectar con Brevo (" + e.getClass().getSimpleName() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MailException(0, "Envío interrumpido", e);
        }
        String text;
        try (InputStream in = res.body()) {
            text = new String(in.readNBytes(MAX_BODY), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new MailException(0, "Respuesta de Brevo ilegible", e);
        }
        JsonNode json = parse(text);
        int status = res.statusCode();
        if (status >= 200 && status < 300) return json;
        throw new MailException(status, describe(status, json.path("message").asString("")));
    }

    private JsonNode parse(String text) {
        if (text.isBlank()) return mapper.createObjectNode();
        try {
            return mapper.readTree(text);
        } catch (JacksonException e) {
            return mapper.createObjectNode();
        }
    }

    /** Mensaje para el superadministrador; el texto de Brevo se recorta y nunca contiene la clave. */
    static String describe(int status, String brevoMessage) {
        String detail = brevoMessage == null || brevoMessage.isBlank() ? "" : ": " + truncate(brevoMessage);
        return switch (status) {
            case 401 -> "Brevo rechazó la clave API o la IP del servidor no está autorizada (HTTP 401)" + detail;
            case 400 -> "Brevo rechazó el mensaje (HTTP 400)" + detail;
            case 402, 403 -> "La cuenta de Brevo no permite este envío (HTTP " + status + ")" + detail;
            case 429 -> "Brevo limitó la tasa de envío (HTTP 429)";
            default -> "Brevo respondió HTTP " + status + detail;
        };
    }

    private static String truncate(String s) {
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= 200 ? one : one.substring(0, 200) + "…";
    }
}
