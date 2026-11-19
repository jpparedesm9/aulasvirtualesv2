package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Consumidor de pagos de prueba para las pruebas de PagoPlux: solo atiende los propósitos «armados» ({@link #arm}); el resto los
 * dejan pasar a los consumidores reales (va primero en el orden de Spring, pero sin armar no reclama nada). {@code quote} fija el
 * importe armado y registra la petición; {@code fulfill} registra el pago y devuelve el id de un {@code billing_payment} mínimo (así
 * el {@code payment_ref} del pedido cumple su clave foránea), idempotente por {@code transactionId}. Llamar a {@link #reset()} en
 * cada prueba.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RecordingPurposeHandler implements PaymentPurposeHandler {

    /** La descripción del pedido de prueba: lleva a propósito {@code &} y {@code =}, que el servicio debe quitar antes del Paybox. */
    public static final String DESCRIPTION = "Compra de prueba & test=1";

    private record Armed(int amountCents, String description) { }

    private final JdbcTemplate jdbc;
    private final Map<String, Armed> armed = new ConcurrentHashMap<>();
    private final List<QuoteRequest> quotes = new CopyOnWriteArrayList<>();
    private final List<PaidIntent> fulfilled = new CopyOnWriteArrayList<>();
    private volatile RuntimeException quoteFailure;

    public RecordingPurposeHandler(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void reset() {
        armed.clear();
        quotes.clear();
        fulfilled.clear();
        quoteFailure = null;
    }

    /** Atiende el propósito con ese importe y la descripción {@link #DESCRIPTION}. */
    public void arm(String purpose, int amountCents) { arm(purpose, amountCents, DESCRIPTION); }

    public void arm(String purpose, int amountCents, String description) { armed.put(purpose, new Armed(amountCents, description)); }

    /** El próximo {@code quote} (y los siguientes, hasta {@link #reset()}) lanza esta excepción, como un 409 del consumidor real. */
    public void failQuoteWith(RuntimeException failure) { this.quoteFailure = failure; }

    /** Las cotizaciones recibidas, en orden. */
    public List<QuoteRequest> quotes() { return List.copyOf(quotes); }

    /** Cada llamada a {@code fulfill}, también las repetidas (el servicio de liquidación debe llamar una sola vez). */
    public List<PaidIntent> fulfilled() { return List.copyOf(fulfilled); }

    @Override
    public boolean supports(String purpose) { return armed.containsKey(purpose); }

    @Override
    public Quote quote(QuoteRequest request) {
        quotes.add(request);
        RuntimeException failure = quoteFailure;
        if (failure != null) throw failure;
        Armed a = armed.get(request.purpose());
        if (a == null) throw new IllegalStateException("Propósito sin armar: " + request.purpose());
        return new Quote(a.amountCents(), a.description());
    }

    @Override
    public UUID fulfill(PaidIntent paid) {
        fulfilled.add(paid);
        // idempotente por (provider, external_ref) como el consumidor real: el índice único parcial decide una carrera
        jdbc.update("""
                INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, provider, external_ref)
                VALUES (?, ?, 'PLATFORM_PLAN', ?, 'COMPLETED', ?, 'PAGOPLUX', ?)
                ON CONFLICT (provider, external_ref) WHERE external_ref IS NOT NULL DO NOTHING""",
                UUID.randomUUID(), paid.tenantId(), paid.amountCents(), Timestamp.from(paid.paidAt()), paid.transactionId());
        return jdbc.queryForObject("SELECT id FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = ?", UUID.class, paid.transactionId());
    }
}
