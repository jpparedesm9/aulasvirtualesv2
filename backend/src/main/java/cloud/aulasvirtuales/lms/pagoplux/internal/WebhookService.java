package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.EcuadorId;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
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
 * Class: WebhookService
 *
 * Webhook de PagoPlux (spec §4.3 y §5): autentica con Basic Auth, valida el cuerpo, guarda el aviso (idempotente por
 * {@code (id_transaccion, state)}) y se lo pasa a {@link SettlementService} (también un aviso repetido cuya primera entrega no llegó a
 * cerrarse). Devuelve el código HTTP a responder: 401 sin credencial válida (cuenta contra el cupo de rechazos por IP), 200 aviso aceptado
 * o repetido, y también 200 para un aviso autenticado con un cuerpo inaceptable, que va a cuarentena (R1 de la ola 1:
 * {@code pagoplux_rejected_notice}, sin el cuerpo, con los nombres de los campos que fallan en el log), salvo si su {@code state} legible es
 * {@code PAGADO}: entonces la fila de cuarentena se guarda y se responde 500 (Ruling 6) para que PagoPlux reintente y un arreglo del analizador
 * recupere el pago solo; 500 también si falla algo recuperable
 * (PagoPlux reintenta), también si no se pueden leer los ajustes (credenciales sin configurar es 401; base caída es 500). Un
 * {@code id_transaccion} o un {@code state} desmesurados no llegan al índice único: el aviso va a cuarentena. Responde con independencia de
 * {@code pagoplux.enabled} (un pago en curso al apagar el interruptor debe quedar registrado) siempre que las credenciales del webhook estén
 * configuradas. No es transaccional: cada escritura del almacén es una transacción corta. Nunca registra el cuerpo, las
 * cabeceras ni la identificación o el nombre del pagador, y no guarda ni uno ni otro en claro (de la identificación solo su HMAC).
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    /** Tope del cuerpo en bytes (spec §5); el controlador lee a lo sumo uno más para saber si se pasó. */
    public static final int MAX_BODY = 16 * 1024;
    /**
     * Tope del {@code state} (sin espacios alrededor) que se guarda en {@code pagoplux_event}: uno más largo no llega a su índice único
     * {@code (transaction_id, state)} (un valor desmesurado daría 500 en bucle) y el aviso va a cuarentena. Los estados reales son palabras
     * cortas ({@code PAGADO}, {@code ANULADO}…).
     */
    public static final int MAX_STATE = 64;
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
     * Function: handle
     *
     * Procesa un aviso del webhook y decide el código HTTP (ver el comentario de la clase). Los 500 hacen que PagoPlux reintente.
     *
     * Parameters:
     *
     *    headers - Nombres de cabecera en minúsculas ({@code authorization}, {@code authentication}); un valor puede ser {@code null}.
     *    rawBody - El cuerpo tal cual llegó, o {@code null} si superó {@link #MAX_BODY}.
     *
     * Returns:
     *
     *    El código HTTP a responder: 200, 401 o 500.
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
        // ya autenticado: un cuerpo inaceptable es un aviso de PagoPlux que un reintento no arreglaría. Va a cuarentena (R1) con 200, que no
        // gasta el cupo de rechazos de la IP (un PAGADO legible, con 500: Ruling 6); solo se guardan el motivo, nombres de campo y valores
        // saneados, nunca el cuerpo
        if (rawBody == null) return rejected(Reason.BODY_TOO_LARGE, List.of(), null, null, null, MAX_BODY + 1, false);
        if (rawBody.length == 0) return rejected(Reason.EMPTY_BODY, List.of(), null, null, null, 0, false);
        if (rawBody.length > MAX_BODY) return rejected(Reason.BODY_TOO_LARGE, List.of(), null, null, null, rawBody.length, false);
        JsonNode n;
        try {
            n = reader.readTree(rawBody);
        } catch (JacksonException e) {
            return rejected(Reason.NOT_JSON, List.of(), null, null, null, rawBody.length, false);
        }
        if (n == null || !n.isObject()) return rejected(Reason.NOT_AN_OBJECT, List.of(), null, null, null, rawBody.length, false);
        String rawTransactionId = text(n, "id_transaccion");
        String rawState = text(n, "state");
        String transactionId = TransactionIds.normalize(rawTransactionId);
        String state = paidOrRaw(rawState);
        Integer amountCents = cents(n.path("amount"));
        if (transactionId == null || state == null || amountCents == null) {
            List<String> bad = new ArrayList<>();
            if (transactionId == null) bad.add("id_transaccion");
            if (state == null) bad.add("state");
            if (amountCents == null) bad.add("amount");
            // lo legible (también un id o un estado desmesurado) se guarda saneado y cortado; un estado de éxito, en su forma canónica
            boolean paid = rawState != null && SettlementService.isPaid(rawState);
            String readableState = paid ? SettlementService.PAID_STATE : rawState;
            // un id que llegó como número JSON se guarda como texto en la fila (para cotejar con el panel), pero no liquida (B2)
            String readableTransactionId = rawTransactionId != null ? rawTransactionId : numberAsText(n.path("id_transaccion"));
            return rejected(Reason.INVALID_FIELDS, bad, readableTransactionId, readableState, amountCents, rawBody.length, paid);
        }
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
            log.warn("Webhook PagoPlux {} ({}) falló: {}", SettlementService.sanitized(transactionId, TransactionIds.MAX), SettlementService.forLog(state),
                    e.getClass().getSimpleName());
            return 500;
        }
    }

    /**
     * Function: authenticated
     *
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

    /**
     * Function: credential
     *
     * {@code [id, secreto]} de un valor {@code Basic base64(id:secreto)}, o {@code null} si no lo es.
     */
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

    /**
     * Function: rejected
     *
     * Cuarentena de un aviso autenticado pero inaceptable (R1): una fila con el motivo, los nombres de los campos que fallan y lo legible
     * saneado (el almacén vuelve a sanear), y 200: PagoPlux no lo reintenta (no lo arreglaría) y no gasta el cupo de rechazos de la IP. Con
     * {@code paid} (el aviso dice {@code PAGADO}: es dinero recibido), la fila se guarda igual pero se responde 500 (Ruling 6): PagoPlux
     * reintenta y, si se arregla el analizador, el reintento liquida solo; cada reintento añade otra fila (no hay índice único) y un 5xx no
     * gasta el cupo de la IP. Nunca guarda el aviso, liquida ni toca pedidos. El log lleva solo el motivo, los nombres de campo y si decía
     * {@code PAGADO}. Si la fila no se puede guardar (base caída), 500 para que PagoPlux reintente.
     */
    private int rejected(Reason reason, List<String> failingFields, String transactionId, String state, Integer amountCents, int bodySize, boolean paid) {
        UUID id;
        try {
            id = events.quarantine(reason, failingFields, SettlementService.sanitized(transactionId, TransactionIds.MAX),
                    SettlementService.sanitized(state, PagoPluxEventStore.QUARANTINE_MAX_STATE), amountCents, bodySize);
        } catch (RuntimeException e) {
            log.warn("Webhook PagoPlux autenticado con un cuerpo inaceptable ({} {}) que no se pudo guardar en cuarentena ({}): se responde 500",
                    reason, failingFields, e.getClass().getSimpleName());
            return 500;
        }
        if (paid) {
            log.warn("Webhook PagoPlux autenticado con un cuerpo inaceptable ({} {}) que dice PAGADO: en cuarentena {}, se responde 500 para que"
                    + " PagoPlux reintente", reason, failingFields, id);
            return 500;
        }
        log.warn("Webhook PagoPlux autenticado con un cuerpo inaceptable ({} {}): en cuarentena {}, se responde 200", reason, failingFields, id);
        return 200;
    }

    /**
     * Function: paidOrRaw
     *
     * El estado sin espacios alrededor; el de éxito se guarda siempre como {@value SettlementService#PAID_STATE} aunque llegue en otras
     * mayúsculas o con espacios (así un mismo aviso no se guarda dos veces y la liquidación lo encuentra). Otro estado, tal cual llegó.
     */
    private static String paidOrRaw(String state) {
        if (state == null) return null;
        if (SettlementService.isPaid(state)) return SettlementService.PAID_STATE;
        String v = state.strip();
        return v.length() > MAX_STATE ? null : v;   // desmesurado: no llega al índice único, el aviso va a cuarentena
    }

    /**
     * Function: text
     *
     * El valor si es un texto no vacío; {@code null} si falta, no es texto o está en blanco.
     */
    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isString() && !v.stringValue().isBlank() ? v.stringValue() : null;
    }

    /**
     * Function: numberAsText
     *
     * Un número JSON como texto, solo para la fila de cuarentena (después se sanea y se corta): entero tal cual, con decimales en su forma
     * de {@link BigDecimal#toString()} (con exponente si lo trae, nunca expandido); {@code null} si no es un número.
     */
    private static String numberAsText(JsonNode v) {
        if (!v.isNumber()) return null;
        return v.isIntegralNumber() ? v.bigIntegerValue().toString() : v.decimalValue().toString();
    }

    /**
     * Function: cents
     *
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

    /**
     * Function: clientIdHash
     *
     * HMAC de la identificación normalizada; sin identificación en el aviso no hay resumen (una liquidación que la exija lo dejará en revisión).
     */
    private String clientIdHash(String clientId) { return clientId == null ? null : hasher.hash(EcuadorId.normalize(clientId)); }

    /**
     * Function: paidAt
     *
     * La hora del pago en UTC, o {@code null} si falta o no tiene el formato: un aviso de dinero no se descarta por la fecha. La
     * {@code fecha} se interpreta como hora de Ecuador ({@code America/Guayaquil}).
     */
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
