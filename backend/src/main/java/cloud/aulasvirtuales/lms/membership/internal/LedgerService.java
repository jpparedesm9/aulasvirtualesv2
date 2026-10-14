package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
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
 * Libro mayor de la institución (spec B §4.5): de solo añadir, un asiento por (pago, tipo). Una venta entra por el importe BRUTO y
 * cuenta como disponible tras {@code billing.hold_days}; reembolsos y disputas restan al instante. La comisión se resta al retirar (C).
 */
@Service
public class LedgerService implements Ledger {

    public static final String SALE = "SALE";
    public static final String REFUND = "REFUND";
    public static final String REVERSAL = "REVERSAL";
    public static final String ADJUSTMENT = "ADJUSTMENT";

    private final LedgerStore store;
    private final BillingTerms terms;

    LedgerService(LedgerStore store, BillingTerms terms) {
        this.store = store;
        this.terms = terms;
    }

    /** Asiento de venta (idempotente por pago). Va en la misma transacción que la inserción del pago. */
    @Transactional
    public boolean recordSale(UUID tenantId, UUID paymentId, long amountCents, Instant paidAt) {
        if (amountCents < 0) throw new IllegalArgumentException("amountCents");
        Instant base = paidAt == null ? Instant.now() : paidAt;
        return store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, SALE, amountCents, base.plus(Duration.ofDays(terms.holdDays())),
                paymentId, null, null, null));
    }

    /** Reembolso o disputa: asiento negativo disponible ya (el saldo puede quedar negativo). Idempotente por (pago, tipo). */
    @Transactional
    public boolean recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents) {
        if (!REFUND.equals(kind) && !REVERSAL.equals(kind)) throw new IllegalArgumentException("kind");
        if (amountCents <= 0) throw new IllegalArgumentException("amountCents");
        return store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, kind, -amountCents, Instant.now(), paymentId, null, null, null));
    }

    /** Corrección auditada (con nota obligatoria): la única forma de enmendar el libro mayor. */
    @Transactional
    public UUID recordAdjustment(UUID tenantId, long amountCents, String note) {
        if (note == null || note.isBlank()) throw new IllegalArgumentException("note");
        LedgerStore.Entry e = new LedgerStore.Entry(UUID.randomUUID(), tenantId, ADJUSTMENT, amountCents, Instant.now(), null, null, note.trim(), null);
        store.insertIfAbsent(e);
        return e.id();
    }

    @Override
    public LedgerBalance balance(UUID tenantId) { return store.balance(tenantId); }

    /** Los últimos {@code months} meses UTC (el actual el último), con ceros donde no hubo asientos. */
    public List<LedgerStore.MonthTotal> lastMonths(UUID tenantId, int months) {
        YearMonth first = YearMonth.now(ZoneOffset.UTC).minusMonths(months - 1L);
        Map<String, LedgerStore.MonthTotal> found = new HashMap<>();
        store.monthly(tenantId, first.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant()).forEach(m -> found.put(m.month(), m));
        List<LedgerStore.MonthTotal> out = new ArrayList<>(months);
        for (int i = 0; i < months; i++) {
            String key = first.plusMonths(i).toString();
            out.add(found.getOrDefault(key, new LedgerStore.MonthTotal(key, 0, 0)));
        }
        return out;
    }
}
