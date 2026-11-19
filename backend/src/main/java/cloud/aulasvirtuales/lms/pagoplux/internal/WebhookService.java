package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Webhook de PagoPlux (spec §4.3 y §5): autentica con Basic Auth, valida el cuerpo, guarda el aviso (idempotente por
 * {@code (id_transaccion, state)}) y se lo pasa a {@link SettlementService} (también un aviso repetido cuya primera entrega no llegó a
 * cerrarse). Devuelve el código HTTP a responder: 401 sin credencial
 * válida o con un cuerpo inaceptable, 200 aviso aceptado o repetido, 500 si falla algo recuperable (PagoPlux reintenta), también si no se
 * pueden leer los ajustes (credenciales sin configurar es 401; base caída es 500). Responde con independencia de {@code pagoplux.enabled}
 * (un pago en curso al apagar el interruptor debe quedar registrado) siempre que las credenciales del webhook estén configuradas. No es transaccional: cada escritura del almacén es una transacción corta. Nunca registra el cuerpo, las
 * cabeceras ni la identificación o el nombre del pagador, y no guarda ni uno ni otro en claro (de la identificación solo su HMAC).
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    /** Tope del cuerpo en bytes (spec §5); el controlador lee a lo sumo uno más para saber si se pasó. */
    public static final int MAX_BODY = 16 * 1024;
    /** Cabeceras donde se acepta la credencial: el manual de PagoPlux es ambiguo (el ejemplo dice {@code Authentication}, la captura {@code Authorization}). */
    public static final String[] CREDENTIAL_HEADERS = {"authorization", "authentication"};
    private static final String BASIC = "basic ";
    /** {@code fecha} del aviso, p. ej. {@code 2020-08-26 09:40:46}: hora de Ecuador (supuesto 2 del spec §10). */
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId GUAYAQUIL = ZoneId.of("America/Guayaquil");
    /** El mayor importe que cabe en los centavos {@code int} de la tabla. */
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Integer.MAX_VALUE, 2);

    private final PagoPluxConfigProvider config;
    private final PagoPluxEventStore events;
    private final IdentificationHasher hasher;
    private final SettlementService settlement;
    /** Los números con decimales se leen exactos ({@link BigDecimal}), no como {@code double}: el importe es dinero. */
    private final ObjectReader reader;

    WebhookService(PagoPluxConfigProvider config, PagoPluxEventStore events, IdentificationHasher hasher, SettlementService settlement, ObjectMapper mapper) {
        this.config = config;
        this.events = events;
        this.hasher = hasher;
        this.settlement = settlement;
        this.reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    /**
     * @param headers nombres de cabecera en minúsculas ({@code authorization}, {@code authentication}); un valor puede ser {@code null}
     * @param rawBody el cuerpo tal cual llegó, o {@code null} si superó {@link #MAX_BODY}
     */
    public int handle(Map<String, String> headers, byte[] rawBody) {
        PagoPluxConfig c;
        try {
            c = config.freshOrThrow();
        } catch (RuntimeException e) {
            // no es «sin configurar» (401, que PagoPlux quizá no reintente): es un fallo recuperable y el aviso de un pago no debe perderse
            log.warn("Webhook PagoPlux: no se pudieron leer los ajustes ({}); se responde 500 para que PagoPlux reintente", e.getClass().getSimpleName());
            return 500;
        }
        if (!authenticated(c, headers)) return 401;
        if (rawBody == null || rawBody.length == 0 || rawBody.length > MAX_BODY) return 401;
        JsonNode n;
        try {
            n = reader.readTree(rawBody);
        } catch (JacksonException e) {
            return 401;
        }
        if (n == null || !n.isObject()) return 401;
        String transactionId = text(n, "id_transaccion");
        String state = text(n, "state");
        Integer amountCents = cents(n.path("amount"));
        if (transactionId == null || state == null || amountCents == null) return 401;
        try {
            Event e = new Event(UUID.randomUUID(), transactionId, state, amountCents, clientIdHash(text(n, "clientID")), text(n, "cardIssuer"), text(n, "cardType"),
                    text(n, "tipoPago"), text(n, "token"), paidAt(text(n, "fecha")), null, null, null, null);
            if (events.insertIfAbsent(e)) {
                settlement.onEvent(e.id());
                return 200;
            }
            // repetido: si la primera entrega se cerró, nada más; si no llegó a cerrarse (caída o liquidación fallida), se reprocesa el aviso
            // guardado, como hace el webhook de PayPal. La liquidación es idempotente: repetirla no duplica nada.
            Optional<Event> stored = events.byTransaction(transactionId, state);
            if (stored.isPresent() && stored.get().processedAt() == null) settlement.onEvent(stored.get().id());
            return 200;
        } catch (RuntimeException e) {
            // sin pimienta, sin base de datos o liquidación fallida: un 5xx hace que PagoPlux reintente (solo la clase: el mensaje podría llevar datos)
            log.warn("Webhook PagoPlux {} ({}) falló: {}", transactionId, state, e.getClass().getSimpleName());
            return 500;
        }
    }

    /**
     * Credencial Basic de {@code Authorization} o de {@code Authentication} contra los ajustes del webhook ({@code c}, leídos sin caché).
     * Sin id y secreto configurados nada pasa: jamás vale un secreto vacío. El secreto puede llevar {@code ':'} (se parte en el primero)
     * y la comparación es en tiempo constante, sin cortar al fallar el id.
     */
    private boolean authenticated(PagoPluxConfig c, Map<String, String> headers) {
        if (blank(c.webhookClientId()) || blank(c.webhookClientSecret())) return false;
        byte[] id = c.webhookClientId().getBytes(StandardCharsets.UTF_8);
        byte[] secret = c.webhookClientSecret().getBytes(StandardCharsets.UTF_8);
        boolean ok = false;
        for (String name : CREDENTIAL_HEADERS) {
            byte[][] given = credential(headers == null ? null : headers.get(name));
            if (given != null) ok |= MessageDigest.isEqual(id, given[0]) & MessageDigest.isEqual(secret, given[1]);
        }
        return ok;
    }

    /** {@code [id, secreto]} de un valor {@code Basic base64(id:secreto)}, o {@code null} si no lo es. */
    private static byte[][] credential(String header) {
        if (header == null) return null;
        String value = header.strip();
        if (value.length() <= BASIC.length() || !value.regionMatches(true, 0, BASIC, 0, BASIC.length())) return null;
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(value.substring(BASIC.length()).strip()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        int colon = decoded.indexOf(':');
        if (colon < 0) return null;
        return new byte[][] {decoded.substring(0, colon).getBytes(StandardCharsets.UTF_8), decoded.substring(colon + 1).getBytes(StandardCharsets.UTF_8)};
    }

    /** El valor si es un texto no vacío; {@code null} si falta, no es texto o está en blanco. */
    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isString() && !v.stringValue().isBlank() ? v.stringValue() : null;
    }

    /**
     * Centavos de un importe positivo con a lo sumo dos decimales (un número JSON, o un texto numérico por si el procesador lo envía así), o
     * {@code null} si falta, no es válido, no es positivo o no cabe en un {@code int}.
     */
    private static Integer cents(JsonNode amount) {
        try {
            BigDecimal v = amount.isNumber() ? amount.decimalValue() : amount.isString() ? new BigDecimal(amount.stringValue().strip()) : null;
            if (v == null || v.signum() <= 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(MAX_AMOUNT) > 0) return null;   // el tope, antes de materializar un exponente enorme
            return v.movePointRight(2).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /** HMAC de la identificación normalizada; sin identificación en el aviso no hay resumen (una liquidación que la exija lo dejará en revisión). */
    private String clientIdHash(String clientId) { return clientId == null ? null : hasher.hash(EcuadorId.normalize(clientId)); }

    /** La hora del pago en UTC, o {@code null} si falta o no tiene el formato: un aviso de dinero no se descarta por la fecha. */
    private static Instant paidAt(String fecha) {
        if (fecha == null) return null;
        try {
            return LocalDateTime.parse(fecha.strip(), FECHA).atZone(GUAYAQUIL).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
}
