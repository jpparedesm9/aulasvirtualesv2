package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Proveedor Cloudflare Email Sending sobre su API REST: {@code Authorization: Bearer}, sin redirecciones, límites de tiempo y
 * de tamaño de respuesta. {@code POST /accounts/{id}/email/sending/send} entrega un mensaje por petición (la API no tiene envío
 * por lotes de mensajes distintos; el paralelismo lo da el {@link MailDispatcher}). {@code GET .../tokens/verify} valida el
 * token sin enviar nada; el permiso «Email Sending: Edit» y el dominio del remitente solo se comprueban al enviar.
 */
@Component
public class CloudflareEmailProvider implements EmailProvider {

    private static final int MAX_REASON = 200;
    private static final Pattern ACCOUNT_ID = Pattern.compile("^[0-9a-fA-F]{32}$");

    private final MailProperties.Cloudflare props;
    private final ProviderHttp http;

    public CloudflareEmailProvider(MailProperties properties, ObjectMapper mapper) {
        this.props = properties.cloudflare();
        this.http = new ProviderHttp("Cloudflare", props.connectTimeout(), mapper);
    }

    @Override
    public String id() { return MailConfig.CLOUDFLARE; }

    @Override
    public void send(MailConfig config, EmailMessage message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("to", message.to());
        body.put("from", config.fromName().isEmpty() ? config.fromAddress() : Map.of("address", config.fromAddress(), "name", config.fromName()));
        body.put("subject", message.subject());
        body.put("text", message.body());
        if (message.html() != null) body.put("html", message.html());
        if (!config.replyTo().isEmpty()) body.put("reply_to", config.replyTo());
        ProviderHttp.Response r = call(config, "POST", account(config) + "/email/sending/send", body);
        if (!r.ok()) throw failure(r);
        // 2xx con el destinatario en permanent_bounces: Cloudflare aceptó la petición pero ese buzón no existe o rechaza el correo
        for (JsonNode bounced : r.json().path("result").path("permanent_bounces")) {
            if (message.to().equalsIgnoreCase(bounced.asString(""))) {
                throw new MailException(r.status(), "Cloudflare no pudo entregar el correo: el destinatario rebotó de forma permanente");
            }
        }
    }

    /**
     * Comprueba el token: primero como token de la cuenta y, si no lo es, como token de usuario (Cloudflare admite ambos para
     * Email Sending). Devuelve el error del intento de cuenta, que es el que menciona el id de cuenta.
     */
    @Override
    public String verify(MailConfig config) {
        ProviderHttp.Response r = call(config, "GET", account(config) + "/tokens/verify", null);
        String kind = "de cuenta";
        if (!r.ok()) {
            ProviderHttp.Response user = call(config, "GET", "/user/tokens/verify", null);
            if (!user.ok()) throw failure(r);
            r = user;
            kind = "de usuario";
        }
        String status = r.json().path("result").path("status").asString("");
        if (!status.isEmpty() && !"active".equals(status)) {
            throw new MailException(0, "El token API de Cloudflare no está activo (estado " + clip(status) + ")");
        }
        return "Token API de Cloudflare válido (token " + kind + ", activo). El permiso Email Sending y el dominio del remitente"
                + " se comprueban al enviar un correo de prueba";
    }

    /** Mensaje para el administrador según el HTTP y el código de error de Cloudflare; {@code reason} solo se usa en 400. */
    static String describe(int status, int code, String reason) {
        return switch (code) {
            case 10102 -> "El token no tiene el permiso «Email Sending: Edit» en la cuenta de Cloudflare";
            case 10103 -> "Cloudflare no admite este tipo de token para Email Sending: crea un token API (no la Global API Key)";
            case 10105 -> "La cuenta de Cloudflare no tiene habilitado Email Sending";
            case 10203 -> "Cloudflare tiene deshabilitado el envío para esta zona o cuenta";
            case 10200 -> "Cloudflare rechazó el mensaje: supera el tamaño máximo (5 MiB)";
            default -> switch (status) {
                case 401 -> "Cloudflare rechazó el token API (falta o no es válido)";
                case 403 -> "Cloudflare no permite el envío con este token (HTTP 403)";
                case 404 -> "Cloudflare no encontró la cuenta: revisa el id de cuenta";
                case 400 -> "Cloudflare rechazó el mensaje: " + clip(reason);
                case 429 -> "Cloudflare limitó la tasa de envíos (HTTP 429)";
                default -> "Cloudflare respondió HTTP " + status;
            };
        };
    }

    private static MailException failure(ProviderHttp.Response r) {
        JsonNode error = r.json().path("errors").path(0);
        return new MailException(r.status(), describe(r.status(), error.path("code").asInt(0), error.path("message").asString("")), r.retryAfter());
    }

    /** Ruta de la cuenta; el id va en la URL, así que se exige su forma real aunque el ajuste ya se haya validado al guardar. */
    private static String account(MailConfig c) {
        if (!ACCOUNT_ID.matcher(c.cloudflareAccountId()).matches()) {
            throw new MailException(0, "El id de cuenta de Cloudflare no es válido (32 caracteres hexadecimales)");
        }
        return "/accounts/" + c.cloudflareAccountId();
    }

    private ProviderHttp.Response call(MailConfig c, String method, String path, Object body) {
        URI uri = URI.create(props.apiBaseUrl().replaceAll("/+$", "") + path);
        HttpRequest.Builder b;
        try {
            b = HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + c.cloudflareApiToken());
        } catch (IllegalArgumentException e) {
            // token con caracteres de control o no válidos para una cabecera HTTP: mensaje fijo, nunca el token
            throw new MailException(0, "El token API contiene caracteres no válidos");
        }
        return http.exchange(b, method, body, props.requestTimeout());
    }

    private static String clip(String s) { return s.length() > MAX_REASON ? s.substring(0, MAX_REASON) + "…" : s; }

    @PreDestroy
    void close() {
        http.close();
    }
}
