package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore.Pack;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Qué se compra y con qué medios en el checkout único (spec 2026-11-21 §5.2): el producto con el precio del catálogo, «IVA incluido» y los
 * medios configurados con su disponibilidad. La disponibilidad sale de las mismas funciones que rechazan al pagar
 * ({@link SubscriptionService#planBlocks}); la referencia, de la misma canonicalización que los propósitos de PagoPlux. Solo lectura: no crea
 * pedidos, no gasta los topes por hora ni llama a PayPal.
 */
@Service
public class CheckoutOptionsService {

    public static final String PAGOPLUX = "PAGOPLUX";
    public static final String PAYPAL = "PAYPAL";

    /** Un medio configurado; {@code reason} y {@code periodEnd} nulos si está disponible. */
    public record Method(String provider, boolean available, String reason, Instant periodEnd) { }

    /** {@code pack} con {@code PACK}; {@code plan} y {@code period} con {@code PLAN}. {@code ref} es la canónica. */
    public record Options(String purpose, String ref, String title, int amountCents, boolean taxIncluded, Pack pack, PlanCatalogService.PriceView plan,
                          SubscriptionPeriod period, List<Method> methods) { }

    private static final int REF_MAX = 64;

    private final SubscriptionService subscriptions;
    private final PlanCatalogService catalog;
    private final AddonPackStore packs;
    private final PayPalConfigProvider paypal;
    private final PagoPluxStatus pagoPlux;

    CheckoutOptionsService(SubscriptionService subscriptions, PlanCatalogService catalog, AddonPackStore packs, PayPalConfigProvider paypal,
                           PagoPluxStatus pagoPlux) {
        this.subscriptions = subscriptions;
        this.catalog = catalog;
        this.packs = packs;
        this.paypal = paypal;
        this.pagoPlux = pagoPlux;
    }

    /** 422 con {@code purpose} distinto de {@code PLAN|PACK} o {@code ref} vacía, larga o mal formada; 404 si el paquete no se vende; el error de {@code purchasable} si el plan no. */
    public Options options(UUID tenantId, String purpose, String ref) {
        if (ref == null || ref.isBlank() || ref.length() > REF_MAX) throw new DomainException(ErrorCode.VALIDATION, "ref");
        if (PagoPluxPackPurpose.PURPOSE.equals(purpose)) return pack(ref);
        if (PagoPluxPlanPurpose.PURPOSE.equals(purpose)) return plan(tenantId, ref);
        throw new DomainException(ErrorCode.VALIDATION, "purpose");
    }

    private Options pack(String ref) {
        String code = PackService.normalizeCode(ref);
        Pack pack = packs.byCode(code).filter(Pack::active).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        // los paquetes no tienen reglas: solo cuenta qué medios están configurados
        return new Options(PagoPluxPackPurpose.PURPOSE, pack.code(), pack.name(), pack.priceCents(), pagoPlux.taxIncluded(), pack, null, null,
                methods(null, null, null));
    }

    private Options plan(UUID tenantId, String ref) {
        PagoPluxPlanPurpose.Ref r = PagoPluxPlanPurpose.parseCanonical(ref);
        Plan plan = subscriptions.purchasable(r.planCode(), r.period());
        SubscriptionService.PlanBlocks blocks = subscriptions.planBlocks(tenantId, plan);
        return new Options(PagoPluxPlanPurpose.PURPOSE, r.canonical(), plan.name(), catalog.priceCents(plan, r.period()), pagoPlux.taxIncluded(),
                null, catalog.view(plan), r.period(), methods(blocks.pagoPlux(), blocks.payPal(), blocks.payPalPeriodEnd()));
    }

    /** Los medios configurados, PagoPlux primero. */
    private List<Method> methods(String pagoPluxBlock, String payPalBlock, Instant payPalPeriodEnd) {
        List<Method> out = new ArrayList<>(2);
        if (pagoPlux.enabled()) out.add(new Method(PAGOPLUX, pagoPluxBlock == null, pagoPluxBlock, null));
        if (paypal.current().configured()) out.add(new Method(PAYPAL, payPalBlock == null, payPalBlock, payPalPeriodEnd));
        return List.copyOf(out);
    }
}
