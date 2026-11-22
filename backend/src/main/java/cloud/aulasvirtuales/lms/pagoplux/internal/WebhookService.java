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
 * PagoPlux webhook (spec §4.3 and §5): authenticates with Basic Auth, validates the body, stores the notice (idempotent by
 * {@code (id_transaccion, state)}) and passes it to {@link SettlementService} (also a repeated notice whose first delivery did not get
 * closed). It returns the HTTP code to answer with: 401 without a valid credential (counts against the per-IP rejection quota), 200 notice
 * accepted or repeated, and also 200 for an authenticated notice with an unacceptable body, which goes to quarantine (R1 of wave 1:
 * {@code pagoplux_rejected_notice}, without the body, with the names of the failing fields in the log), except if its readable
 * {@code state} is {@code PAGADO}: then the quarantine row is stored and 500 is answered (Ruling 6) so that PagoPlux retries and a fix of
 * the parser recovers the payment on its own; 500 also if something recoverable fails (PagoPlux retries), also if the settings cannot be
 * read (credentials not configured is 401; database down is 500). An oversized {@code id_transaccion} or {@code state} does not reach the
 * unique index: the notice goes to quarantine. It answers regardless of {@code pagoplux.enabled} (a payment in progress when the switch is
 * turned off must be recorded) as long as the webhook credentials are configured. It is not transactional: each store write is a short
 * transaction. It never logs the body, the headers or the payer's identification or name, and stores neither in plain text (of the
 * identification only its HMAC).
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    /** Body cap in bytes (spec §5); the controller reads at most one more to know whether it was exceeded. */
    public static final int MAX_BODY = 16 * 1024;
    /**
     * Cap of the {@code state} (without surrounding spaces) stored in {@code pagoplux_event}: a longer one does not reach its unique index
     * {@code (transaction_id, state)} (an oversized value would give 500 in a loop) and the notice goes to quarantine. Real states are
     * short words ({@code PAGADO}, {@code ANULADO}…).
     */
    public static final int MAX_STATE = 64;
    /** Headers where the credential is accepted: PagoPlux's manual is ambiguous (the example says {@code Authentication}, the screenshot {@code Authorization}). */
    public static final String[] CREDENTIAL_HEADERS = {"authorization", "authentication"};
    private static final String BASIC = "basic ";
    /** The notice's {@code fecha}, e.g. {@code 2020-08-26 09:40:46}: Ecuador time (assumption 2 of spec §10). */
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId GUAYAQUIL = ZoneId.of("America/Guayaquil");
    /** The largest amount that fits in the table's {@code int} cents. */
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Integer.MAX_VALUE, 2);

    private final PagoPluxConfigProvider config;
    private final PagoPluxEventStore events;
    private final IdentificationHasher hasher;
    private final SettlementService settlement;
    /** Numbers with decimals are read exactly ({@link BigDecimal}), not as {@code double}: the amount is money. */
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
     * Processes a webhook notice and decides the HTTP code (see the class comment). The 500s make PagoPlux retry.
     *
     * Parameters:
     *
     *    headers - Lower-case header names ({@code authorization}, {@code authentication}); a value may be {@code null}.
     *    rawBody - The body exactly as it arrived, or {@code null} if it exceeded {@link #MAX_BODY}.
     *
     * Returns:
     *
     *    The HTTP code to answer with: 200, 401 or 500.
     */
    public int handle(Map<String, String> headers, byte[] rawBody) {
        PagoPluxConfig c;
        try {
            c = config.freshOrThrow();
        } catch (RuntimeException e) {
            // it is not «not configured» (401, which PagoPlux may not retry): it is a recoverable failure and a payment's notice must not
            // be lost
            log.warn("Webhook PagoPlux: no se pudieron leer los ajustes ({}); se responde 500 para que PagoPlux reintente", e.getClass().getSimpleName());
            return 500;
        }
        if (!authenticated(c, headers)) return 401;
        // already authenticated: an unacceptable body is a PagoPlux notice that a retry would not fix. It goes to quarantine (R1) with 200,
        // which does not spend the IP's rejection quota (a readable PAGADO, with 500: Ruling 6); only the reason, field names and sanitized
        // values are stored, never the body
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
            // what is readable (also an oversized id or state) is stored sanitized and cut; a success state, in its canonical form
            boolean paid = rawState != null && SettlementService.isPaid(rawState);
            String readableState = paid ? SettlementService.PAID_STATE : rawState;
            // an id that arrived as a JSON number is stored as text in the row (to cross-check with the dashboard), but does not settle
            // (B2)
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
            // repeated: if the first delivery was closed, nothing more; if it did not get closed (crash or failed settlement), the stored
            // notice is reprocessed, as the PayPal webhook does. The settlement is idempotent: repeating it duplicates nothing.
            Optional<Event> stored = events.byTransaction(transactionId, state);
            if (stored.isPresent() && stored.get().processedAt() == null) settlement.onEvent(stored.get().id());
            return 200;
        } catch (RuntimeException e) {
            // without a pepper, without a database or failed settlement: a 5xx makes PagoPlux retry (class only: the message could carry
            // data)
            log.warn("Webhook PagoPlux {} ({}) falló: {}", SettlementService.sanitized(transactionId, TransactionIds.MAX), SettlementService.forLog(state),
                    e.getClass().getSimpleName());
            return 500;
        }
    }

    /**
     * Function: authenticated
     *
     * Basic credential from {@code Authorization} or {@code Authentication} against the webhook settings ({@code c}, read without cache).
     * Without a configured id and secret nothing passes: an empty secret is never valid. The secret may carry {@code ':'} (it is split at
     * the first one) and the comparison is constant-time, without cutting short when the id fails.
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
     * {@code [id, secret]} from a {@code Basic base64(id:secret)} value, or {@code null} if it is not one.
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
     * Quarantine of an authenticated but unacceptable notice (R1): a row with the reason, the names of the failing fields and the sanitized
     * readable values (the store sanitizes again), and 200: PagoPlux does not retry it (it would not fix it) and it does not spend the IP's
     * rejection quota. With {@code paid} (the notice says {@code PAGADO}: it is money received), the row is stored all the same but 500 is
     * answered (Ruling 6): PagoPlux retries and, if the parser is fixed, the retry settles on its own; each retry adds another row (there
     * is no unique index) and a 5xx does not spend the IP's quota. It never stores the notice, settles or touches orders. The log carries
     * only the reason, the field names and whether it said {@code PAGADO}. If the row cannot be stored (database down), 500 so that
     * PagoPlux retries.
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
     * The state without surrounding spaces; the success one is always stored as {@value SettlementService#PAID_STATE} even if it arrives in
     * other capitalization or with spaces (so one same notice is not stored twice and the settlement finds it). Any other state, as it
     * arrived.
     */
    private static String paidOrRaw(String state) {
        if (state == null) return null;
        if (SettlementService.isPaid(state)) return SettlementService.PAID_STATE;
        String v = state.strip();
        return v.length() > MAX_STATE ? null : v;   // oversized: it does not reach the unique index, the notice goes to quarantine
    }

    /**
     * Function: text
     *
     * The value if it is a non-empty text; {@code null} if it is missing, not text or blank.
     */
    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isString() && !v.stringValue().isBlank() ? v.stringValue() : null;
    }

    /**
     * Function: numberAsText
     *
     * A JSON number as text, only for the quarantine row (it is sanitized and cut afterwards): an integer as is, with decimals in its
     * {@link BigDecimal#toString()} form (with exponent if it carries one, never expanded); {@code null} if it is not a number.
     */
    private static String numberAsText(JsonNode v) {
        if (!v.isNumber()) return null;
        return v.isIntegralNumber() ? v.bigIntegerValue().toString() : v.decimalValue().toString();
    }

    /**
     * Function: cents
     *
     * Cents of a positive amount with at most two decimals (a JSON number, or a numeric text in case the processor sends it that way), or
     * {@code null} if it is missing, not valid, not positive or does not fit in an {@code int}.
     */
    private static Integer cents(JsonNode amount) {
        try {
            BigDecimal v = amount.isNumber() ? amount.decimalValue() : amount.isString() ? new BigDecimal(amount.stringValue().strip()) : null;
            if (v == null || v.signum() <= 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(MAX_AMOUNT) > 0) return null;   // the cap, before materializing a huge exponent
            return v.movePointRight(2).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /**
     * Function: clientIdHash
     *
     * HMAC of the normalized identification; without an identification in the notice there is no digest (a settlement that requires it will
     * leave it in review).
     */
    private String clientIdHash(String clientId) { return clientId == null ? null : hasher.hash(EcuadorId.normalize(clientId)); }

    /**
     * Function: paidAt
     *
     * The payment time in UTC, or {@code null} if it is missing or not in the format: a money notice is not discarded because of the date.
     * The {@code fecha} is interpreted as Ecuador time ({@code America/Guayaquil}).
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
