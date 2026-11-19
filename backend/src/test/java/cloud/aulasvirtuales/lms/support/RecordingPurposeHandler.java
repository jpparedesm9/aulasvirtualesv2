package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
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
    private final List<String> fulfillThreads = new CopyOnWriteArrayList<>();
    private final List<PaidIntent> attempts = new CopyOnWriteArrayList<>();
    private final AtomicReference<RuntimeException> fulfillFailure = new AtomicReference<>();
    private volatile RuntimeException quoteFailure;
    private volatile Duration fulfillDelay = Duration.ZERO;
    private volatile UnaryOperator<String> canonicalizer;

    public RecordingPurposeHandler(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void reset() {
        armed.clear();
        quotes.clear();
        fulfilled.clear();
        fulfillThreads.clear();
        attempts.clear();
        fulfillFailure.set(null);
        quoteFailure = null;
        fulfillDelay = Duration.ZERO;
        canonicalizer = null;
    }

    /** Atiende el propósito con ese importe y la descripción {@link #DESCRIPTION}. */
    public void arm(String purpose, int amountCents) { arm(purpose, amountCents, DESCRIPTION); }

    public void arm(String purpose, int amountCents, String description) { armed.put(purpose, new Armed(amountCents, description)); }

    /** El próximo {@code quote} (y los siguientes, hasta {@link #reset()}) lanza esta excepción, como un 409 del consumidor real. */
    public void failQuoteWith(RuntimeException failure) { this.quoteFailure = failure; }

    /** {@code canonicalRef} usa esta función (hasta {@link #reset()}) en vez de la de la SPI por omisión (quitar espacios alrededor). */
    public void canonicalizeWith(UnaryOperator<String> canonicalizer) { this.canonicalizer = canonicalizer; }

    /** Las cotizaciones recibidas, en orden. */
    public List<QuoteRequest> quotes() { return List.copyOf(quotes); }

    /** Cada llamada a {@code fulfill} que terminó bien, también las repetidas (el servicio de liquidación debe llamar una sola vez). */
    public List<PaidIntent> fulfilled() { return List.copyOf(fulfilled); }

    /** Cada llamada a {@code fulfill}, también las que fallaron (para contar reintentos). */
    public List<PaidIntent> attempts() { return List.copyOf(attempts); }

    /** Los nombres de los hilos que completaron cada {@code fulfill}, en el mismo orden que {@link #fulfilled()}. */
    public List<String> fulfillThreads() { return List.copyOf(fulfillThreads); }

    /** El próximo {@code fulfill} (solo ese) lanza esta excepción antes de registrar nada, como un consumidor real caído. */
    public void failNextFulfillWith(RuntimeException failure) { fulfillFailure.set(failure); }

    /** Cada {@code fulfill} espera esto antes de asentar el pago: abre la ventana de las carreras en las pruebas de concurrencia. */
    public void slowFulfill(Duration delay) { this.fulfillDelay = delay; }

    @Override
    public boolean supports(String purpose) { return armed.containsKey(purpose); }

    @Override
    public String canonicalRef(String ref) {
        UnaryOperator<String> c = canonicalizer;
        return c == null ? PaymentPurposeHandler.super.canonicalRef(ref) : c.apply(ref);
    }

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
        attempts.add(paid);
        RuntimeException failure = fulfillFailure.getAndSet(null);
        if (failure != null) throw failure;
        if (!fulfillDelay.isZero()) {
            try {
                Thread.sleep(fulfillDelay.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        fulfilled.add(paid);
        fulfillThreads.add(Thread.currentThread().getName());
        // idempotente por (provider, external_ref) como el consumidor real: el índice único parcial decide una carrera
        jdbc.update("""
                INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, provider, external_ref)
                VALUES (?, ?, 'PLATFORM_PLAN', ?, 'COMPLETED', ?, 'PAGOPLUX', ?)
                ON CONFLICT (provider, external_ref) WHERE external_ref IS NOT NULL DO NOTHING""",
                UUID.randomUUID(), paid.tenantId(), paid.amountCents(), Timestamp.from(paid.paidAt()), paid.transactionId());
        return jdbc.queryForObject("SELECT id FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = ?", UUID.class, paid.transactionId());
    }
}
