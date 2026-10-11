package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Proveedor Brevo sobre su API transaccional v3 (spec §3): cabecera {@code api-key}, sin redirecciones, límites de tiempo y de
 * tamaño de respuesta. {@code GET /account} valida la clave sin enviar nada; {@code POST /smtp/email} entrega el mensaje.
 */
@Component
public class BrevoEmailProvider implements EmailProvider {

    private static final int MAX_BODY = 64 * 1024;
    private static final int MAX_REASON = 200;

    private final MailProperties.Brevo props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();

    public BrevoEmailProvider(MailProperties properties, ObjectMapper mapper) {
        this.props = properties.brevo();
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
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
        long deadline = System.nanoTime() + props.requestTimeout().toNanos();
        HttpRequest.Builder b;
        try {
            b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout()).header("api-key", c.brevoApiKey()).header("Accept", "application/json");
        } catch (IllegalArgumentException e) {
            // clave con caracteres de control o no válidos para una cabecera HTTP: mensaje fijo, nunca la clave
            throw new MailException(0, "La clave API contiene caracteres no válidos");
        }
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json; charset=utf-8").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            pending = http.sendAsync(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            // HttpRequest.timeout solo cubre hasta las cabeceras: el plazo total (cabeceras + cuerpo) se impone aquí
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(MAX_BODY + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (bytes.length > MAX_BODY) throw new MailException(0, "Respuesta de Brevo demasiado grande");
            JsonNode json = parse(bytes);
            int status = r.statusCode();
            if (status < 200 || status >= 300) throw new MailException(status, describe(status, json.path("message").asString("")));
            return json;
        } catch (TimeoutException e) {
            throw new MailException(0, "Tiempo de espera agotado con Brevo");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) throw new MailException(0, "Tiempo de espera agotado con Brevo");
            throw new MailException(0, "Sin conexión con Brevo (" + cause.getClass().getSimpleName() + ")", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MailException(0, "Petición a Brevo interrumpida");
        } catch (JacksonException e) {
            throw new MailException(0, "No se pudo preparar la petición a Brevo", e);
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* ya se descarta la conexión */ }
            }
        }
    }

    /** Cuerpo de respuesta como JSON; vacío o ilegible vale como objeto vacío (Brevo ya aceptó o rechazó por el HTTP). */
    private JsonNode parse(byte[] bytes) {
        try {
            return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
        } catch (JacksonException e) {
            return mapper.createObjectNode();
        }
    }

    private static long remaining(long deadline) { return Math.max(1, deadline - System.nanoTime()); }

    @PreDestroy
    void close() {
        reader.shutdownNow();
        http.close();
    }
}
