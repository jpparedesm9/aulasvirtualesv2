package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore.Pack;
import cloud.aulasvirtuales.lms.billing.internal.PackOrderStore.Order;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Compra de paquetes (ADR-0101 §3) con PayPal Orders v2: se crea un pedido con el importe del paquete, la institución lo aprueba en PayPal,
 * y al volver (o por el webhook {@code PAYMENT.CAPTURE.COMPLETED}, lo que llegue antes) se captura y se acreditan las unidades. La
 * acreditación es idempotente: la fila del pedido pasa a COMPLETED una sola vez y solo quien la pasa inserta los créditos y el pago.
 */
@Service
public class PackService {

    private static final Logger log = LoggerFactory.getLogger(PackService.class);
    public static final String CUSTOM_PREFIX = "pack:";

    public record Checkout(UUID orderId, String approveUrl) { }

    private final AddonPackStore packs;
    private final PackOrderStore orders;
    private final CreditStore credits;
    private final PaymentStore payments;
    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final TenantLookup tenants;
    private final EntitlementService entitlements;
    private final TransactionTemplate tx;

    PackService(AddonPackStore packs, PackOrderStore orders, CreditStore credits, PaymentStore payments, PayPalClient paypal, PayPalConfigProvider config,
                TenantLookup tenants, EntitlementService entitlements, PlatformTransactionManager txManager) {
        this.packs = packs;
        this.orders = orders;
        this.credits = credits;
        this.payments = payments;
        this.paypal = paypal;
        this.config = config;
        this.tenants = tenants;
        this.entitlements = entitlements;
        this.tx = new TransactionTemplate(txManager);
    }

    public Checkout checkout(UUID tenantId, UUID actor, String packCode) {
        Pack pack = packs.byCode(packCode.trim().toUpperCase(Locale.ROOT)).filter(Pack::active).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        UUID id = UUID.randomUUID();
        String hostname = tenants.byId(tenantId).orElseThrow().primaryHostname();
        String base = "https://" + hostname + "/admin/billing";
        PayPalClient.Order created = paypal.createOrder(c, pack.priceCents(), "Aulas Virtuales · " + pack.name(), CUSTOM_PREFIX + id,
                base + "?pack=return&order=" + id, base + "?pack=cancel");
        if (created.approveUrl() == null) throw new DomainException(ErrorCode.PAYPAL_ERROR);
        orders.insert(new Order(id, tenantId, pack.code(), created.id(), PackOrderStore.CREATED, pack.priceCents(), actor, Instant.now(), null));
        return new Checkout(id, created.approveUrl());
    }

    /** Retorno de PayPal: captura el pedido si hace falta y acredita. {@code false} si PayPal aún no lo da por pagado. */
    public boolean afterReturn(UUID tenantId, UUID orderId) {
        Order o = orders.byId(orderId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (PackOrderStore.COMPLETED.equals(o.status())) return true;
        PayPalConfig c = config.current();
        PayPalClient.Order remote = paypal.getOrder(c, o.paypalOrderId());
        if ("APPROVED".equals(remote.status())) {
            try {
                remote = paypal.captureOrder(c, o.paypalOrderId());
            } catch (DomainException e) {
                remote = paypal.getOrder(c, o.paypalOrderId());   // ya capturado por el webhook u otro retorno: se relee
            }
        }
        if (!"COMPLETED".equals(remote.status())) return false;
        credit(o, remote.captureId(), remote.amountCents() == null ? o.amountCents() : remote.amountCents());
        return true;
    }

    /**
     * Webhook {@code PAYMENT.CAPTURE.COMPLETED} con {@code custom_id = pack:<pedido>}: acredita si no se hizo ya.
     * @return nota para el evento: {@code null} si se acreditó (o ya estaba), «unknown capture» si la captura no es de un paquete nuestro
     */
    public String onCaptureCompleted(String customId, String captureId, Integer amountCents) {
        if (customId == null || !customId.startsWith(CUSTOM_PREFIX)) return "unknown capture";
        UUID id;
        try {
            id = UUID.fromString(customId.substring(CUSTOM_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            return "unknown pack order";
        }
        Optional<Order> o = orders.byId(id);
        if (o.isEmpty()) return "unknown pack order";
        credit(o.get(), captureId, amountCents == null ? o.get().amountCents() : amountCents);
        return null;
    }

    public void cancel(UUID tenantId, UUID orderId) {
        orders.byId(orderId).filter(x -> x.tenantId().equals(tenantId)).ifPresent(o -> orders.cancel(o.id()));
    }

    private void credit(Order o, String captureId, int amountCents) {
        Pack pack = packs.byCode(o.packCode()).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        tx.executeWithoutResult(s -> {
            if (!orders.complete(o.id())) return;   // otro camino (webhook o retorno) ya acreditó
            String reference = "PayPal " + (captureId == null ? o.paypalOrderId() : captureId);
            credits.insert(new CreditStore.Credit(UUID.randomUUID(), o.tenantId(), pack.kind(), pack.units(), "PAYPAL_ORDER", reference, pack.name(), o.createdBy(), Instant.now()));
            if (pack.bonusKind() != null && pack.bonusUnits() != null) {
                credits.insert(new CreditStore.Credit(UUID.randomUUID(), o.tenantId(), pack.bonusKind(), pack.bonusUnits(), "PAYPAL_ORDER", reference, pack.name() + " (bonificación)",
                        o.createdBy(), Instant.now()));
            }
            payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), o.tenantId(), null, "ADDON_PACK", amountCents,
                    captureId == null ? "ORDER-" + o.paypalOrderId() : captureId, "COMPLETED", Instant.now(), null));
            log.info("Paquete {} acreditado a la institución {} (pedido {})", pack.code(), o.tenantId(), o.id());
        });
        entitlements.invalidate(o.tenantId());
    }

    static CreditKind kindOf(Pack p) { return p.kind(); }
}
