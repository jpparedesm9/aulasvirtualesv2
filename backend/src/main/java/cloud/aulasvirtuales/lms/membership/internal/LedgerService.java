package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: LedgerService
 *
 * Libro mayor de la institución (spec B §4.5, «dinero correcto» §4.1): de solo añadir. Una venta entra NETA: el bruto ({@code SALE}) menos
 * la tarifa del procesador ({@code PROCESSOR_FEE}) y la comisión de la plataforma ({@code SALE_COMMISSION}), los tres disponibles tras
 * {@code billing.hold_days}; reembolsos y disputas restan al instante, nunca más que el pago, y devuelven la parte proporcional de la
 * comisión ({@code COMMISSION_REFUND}).
 */
@Service
public class LedgerService implements Ledger {

    /**
     * Constants: Tipos de asiento
     *
     *    SALE              - Bruto de una venta, positivo.
     *    PROCESSOR_FEE     - Tarifa del procesador, negativa.
     *    SALE_COMMISSION   - Comisión de la plataforma, negativa.
     *    COMMISSION_REFUND - Parte de la comisión que se devuelve con un reembolso, positiva.
     *    REFUND            - Reembolso, negativo, disponible ya.
     *    REVERSAL          - Reversión o disputa, negativa, disponible ya.
     *    ADJUSTMENT        - Corrección manual auditada, con signo.
     */
    public static final String SALE = "SALE";
    public static final String PROCESSOR_FEE = "PROCESSOR_FEE";
    public static final String SALE_COMMISSION = "SALE_COMMISSION";
    public static final String COMMISSION_REFUND = "COMMISSION_REFUND";
    public static final String REFUND = "REFUND";
    public static final String REVERSAL = "REVERSAL";
    public static final String ADJUSTMENT = "ADJUSTMENT";
    /**
     * Constant: AVAILABLE_NOW
     *
     * Fecha de disponibilidad de todo asiento que cuenta de inmediato (reembolso, reversión, devolución de comisión, ajuste): una
     * constante y no el reloj de la JVM, que podría ir por delante del de la base de datos y dejarlo «pendiente».
     */
    public static final Instant AVAILABLE_NOW = Instant.EPOCH;

    private final LedgerStore store;
    private final BillingTerms terms;

    LedgerService(LedgerStore store, BillingTerms terms) {
        this.store = store;
        this.terms = terms;
    }

    /**
     * Function: recordSale
     *
     * Asientos de la venta: bruto, tarifa y comisión, con la misma fecha de disponibilidad; se omite el de importe 0. Idempotente por
     * (pago, tipo). Va en la misma transacción que la inserción del pago. {@code true} si se escribió algún asiento.
     *
     * Parameters:
     *
     *    tenantId   - Institución que vende.
     *    paymentId  - {@code billing_payment.id} de la venta.
     *    grossCents - Bruto cobrado.
     *    charges    - Tarifa y comisión fijadas al vender.
     *    paidAt     - Hora del cobro; la disponibilidad es esa hora más {@code billing.hold_days}.
     *
     * Returns:
     *
     *    Verdadero si se escribió algún asiento.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si el bruto es negativo o el neto resulta negativo.
     */
    @Transactional
    public boolean recordSale(UUID tenantId, UUID paymentId, int grossCents, SaleCharges charges, Instant paidAt) {
        if (grossCents < 0 || charges.netCents(grossCents) < 0) throw new IllegalArgumentException("grossCents");
        Instant available = (paidAt == null ? Instant.now() : paidAt).plus(Duration.ofDays(terms.holdDays()));
        boolean wrote = saleEntry(tenantId, paymentId, SALE, grossCents, available);
        wrote |= saleEntry(tenantId, paymentId, PROCESSOR_FEE, -charges.feeCents(), available);
        wrote |= saleEntry(tenantId, paymentId, SALE_COMMISSION, -charges.commissionCents(), available);
        return wrote;
    }

    private boolean saleEntry(UUID tenantId, UUID paymentId, String kind, long amountCents, Instant available) {
        return amountCents != 0 && store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, kind, amountCents, available, paymentId, null, null, null, null));
    }

    /**
     * Function: recordReversal
     *
     * Reembolso o reversión de {@code amountCents} (positivo), disponible ya; el saldo puede quedar negativo. El débito se limita a lo
     * que queda por reembolsar del pago (bruto menos los {@code REFUND} y {@code REVERSAL} ya asentados, con referencia o sin ella).
     * La comisión se devuelve sobre el ACUMULADO: {@code round(comisión × (ya reembolsado + débito) / bruto) − comisión ya devuelta}
     * (mitad hacia arriba, entre 0 y lo que queda de comisión), con la misma referencia; así un pago reembolsado del todo devuelve
     * exactamente su comisión, sin céntimos perdidos por redondear cada parcial. Va dentro de la transacción del webhook, con la fila del pago ya bloqueada: dos
     * reembolsos simultáneos no ven el mismo resto.
     *
     * Parameters:
     *
     *    tenantId    - Institución dueña del pago.
     *    paymentId   - Pago reembolsado.
     *    kind        - {@code REFUND} o {@code REVERSAL}.
     *    amountCents - Importe pedido, positivo.
     *    externalRef - Referencia en la pasarela (id del reembolso); da la idempotencia.
     *    charges     - Bruto y comisión del pago.
     *
     * Returns:
     *
     *    Centavos debitados; 0 si la referencia ya estaba asentada o no queda nada por reembolsar.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si el tipo no es {@code REFUND} ni {@code REVERSAL}, el importe no es positivo o falta la referencia.
     */
    @Transactional
    public long recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents, String externalRef, MembershipPayments.PaymentCharges charges) {
        return recordReversal(tenantId, paymentId, kind, amountCents, externalRef, charges, null);
    }

    /**
     * Function: recordReversal
     *
     * Como {@link #recordReversal(UUID, UUID, String, long, String, MembershipPayments.PaymentCharges)}, con una nota en el asiento del débito (el reembolso manual del portal).
     */
    @Transactional
    public long recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents, String externalRef, MembershipPayments.PaymentCharges charges,
                               String note) {
        if (!REFUND.equals(kind) && !REVERSAL.equals(kind)) throw new IllegalArgumentException("kind");
        if (amountCents <= 0) throw new IllegalArgumentException("amountCents");
        if (externalRef == null || externalRef.isBlank()) throw new IllegalArgumentException("externalRef");
        long refunded = -store.sumOfPayment(paymentId, REFUND, REVERSAL);
        long debit = Math.min(amountCents, charges.amountCents() - refunded);
        if (debit <= 0) return 0;
        if (!store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, kind, -debit, AVAILABLE_NOW, paymentId, null, note, externalRef, null))) return 0;
        long alreadyReturned = store.sumOfPayment(paymentId, COMMISSION_REFUND);
        long returned = Math.min(Math.max(commissionShare(charges, refunded + debit) - alreadyReturned, 0), charges.commissionCents() - alreadyReturned);
        if (returned > 0) {
            store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, COMMISSION_REFUND, returned, AVAILABLE_NOW, paymentId, null, null, externalRef, null));
        }
        return debit;
    }

    /**
     * Function: commissionShare
     *
     * {@code comisión × reembolsado / bruto}, redondeado mitad hacia arriba (todo no negativo; cabe en long: int × int).
      */
    static long commissionShare(MembershipPayments.PaymentCharges charges, long refundedCents) {
        long gross = charges.amountCents();
        if (gross <= 0 || charges.commissionCents() <= 0) return 0;
        return (2 * charges.commissionCents() * refundedCents + gross) / (2 * gross);
    }

    /**
     * Function: refundedCents
     *
     * Centavos ya reembolsados del pago (en positivo): sus {@code REFUND} y {@code REVERSAL}, con referencia o sin ella.
     */
    public long refundedCents(UUID paymentId) { return -store.sumOfPayment(paymentId, REFUND, REVERSAL); }

    /**
     * Function: hasReference
     *
     * ¿Ya hay un asiento de ese tipo con esa referencia externa (un reenvío del mismo reembolso)?
     */
    public boolean hasReference(String kind, String externalRef) { return store.hasReference(kind, externalRef); }

    /**
     * Function: ofReference
     *
     * El pago y el importe del asiento de ese tipo con esa referencia externa, si lo hay (la referencia es única por tipo).
     */
    public java.util.Optional<LedgerStore.Referenced> ofReference(String kind, String externalRef) { return store.ofReference(kind, externalRef); }

    /**
     * Function: recordAdjustment
     *
     * Corrección auditada (con nota obligatoria): la única forma de enmendar el libro mayor. Disponible ya.
     *
     * Parameters:
     *
     *    tenantId    - Institución cuyo saldo se corrige.
     *    amountCents - Importe firmado en centavos.
     *    note        - Motivo; obligatorio.
     *
     * Returns:
     *
     *    El id del asiento.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si la nota falta o está en blanco.
     */
    @Transactional
    public UUID recordAdjustment(UUID tenantId, long amountCents, String note) {
        if (note == null || note.isBlank()) throw new IllegalArgumentException("note");
        LedgerStore.Entry e = new LedgerStore.Entry(UUID.randomUUID(), tenantId, ADJUSTMENT, amountCents, AVAILABLE_NOW, null, null, note.trim(), null, null);
        store.insertIfAbsent(e);
        return e.id();
    }

    @Override
    public UUID adjust(UUID tenantId, long amountCents, String note) { return recordAdjustment(tenantId, amountCents, note); }

    @Override
    public LedgerBalance balance(UUID tenantId) { return store.balance(tenantId); }

    /**
     * Function: lastMonths
     *
     * Los últimos {@code months} meses UTC (el actual el último), con ceros donde no hubo asientos.
      */
    public List<LedgerStore.MonthTotal> lastMonths(UUID tenantId, int months) {
        YearMonth first = YearMonth.now(ZoneOffset.UTC).minusMonths(months - 1L);
        Map<String, LedgerStore.MonthTotal> found = new HashMap<>();
        store.monthly(tenantId, first.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant()).forEach(m -> found.put(m.month(), m));
        List<LedgerStore.MonthTotal> out = new ArrayList<>(months);
        for (int i = 0; i < months; i++) {
            String key = first.plusMonths(i).toString();
            out.add(found.getOrDefault(key, LedgerStore.MonthTotal.empty(key)));
        }
        return out;
    }
}
