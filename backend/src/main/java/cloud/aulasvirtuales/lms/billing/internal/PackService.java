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
 * Class: PackService
 *
 * Purchase of packs (ADR-0101 §3) with PayPal Orders v2: an order is created with the pack's amount, the institution approves it in PayPal,
 * and on return (or through the {@code PAYMENT.CAPTURE.COMPLETED} webhook, whichever arrives first) it is captured and the units are
 * credited. The crediting is idempotent: the order row moves to COMPLETED only once and only whoever moves it inserts the credits and the
 * payment.
 */
@Service
public class PackService {

    private static final Logger log = LoggerFactory.getLogger(PackService.class);
    public static final String CUSTOM_PREFIX = "pack:";

    /**
     * Class: Checkout
     *
     * The created order and the PayPal link where the institution approves it.
     */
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

    /**
     * Function: checkout
     *
     * Creates in PayPal Orders v2 the order with the catalog amount and stores it as CREATED.
     *
     * Parameters:
     *
     *    tenantId - Institution that buys.
     *    actor    - User who buys.
     *    packCode - Pack code, regardless of case or spaces.
     *
     * Returns:
     *
     *    The order id and the approval link.
     *
     * Throws:
     *
     *    DomainException - {@code PACK_NOT_FOUND} if it does not exist or is inactive; {@code PAYPAL_NOT_CONFIGURED}; {@code PAYPAL_ERROR}
     *    if PayPal returns no approval link.
     */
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

    /**
     * Function: afterReturn
     *
     * PayPal return: captures the order if needed and credits. {@code false} if PayPal does not yet consider it paid.
     *
     * Parameters:
     *
     *    tenantId - Requester's institution.
     *    orderId  - Order that came back from PayPal.
     *
     * Returns:
     *
     *    True if the order ended up credited.
     *
     * Throws:
     *
     *    DomainException - 404 if the order does not exist or belongs to another institution.
     */
    public boolean afterReturn(UUID tenantId, UUID orderId) {
        Order o = orders.byId(orderId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (PackOrderStore.COMPLETED.equals(o.status())) return true;
        PayPalConfig c = config.current();
        PayPalClient.Order remote = paypal.getOrder(c, o.paypalOrderId());
        if ("APPROVED".equals(remote.status())) {
            try {
                remote = paypal.captureOrder(c, o.paypalOrderId());
            } catch (DomainException e) {
                remote = paypal.getOrder(c, o.paypalOrderId());   // already captured by the webhook or another return: it is re-read
            }
        }
        if (!"COMPLETED".equals(remote.status())) return false;
        credit(o, remote.captureId(), remote.amountCents() == null ? o.amountCents() : remote.amountCents());
        return true;
    }

    /**
     * Function: onCaptureCompleted
     *
     * {@code PAYMENT.CAPTURE.COMPLETED} webhook whose {@code custom_id} is {@code pack:} plus the order id: credits if that was not already
     * done.
     *
     * Parameters:
     *
     *    customId    - {@code custom_id} of the capture.
     *    captureId   - Capture id in PayPal.
     *    amountCents - Amount captured; if null, the order's is used.
     *
     * Returns:
     *
     *    The note for the event: {@code null} if it was credited (or already was), «unknown capture» if the capture is not for one of our
     *    packs, «unknown pack order» if the order does not exist.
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

    /**
     * Function: cancel
     *
     * Cancels the institution's order, if it exists and is theirs.
     */
    public void cancel(UUID tenantId, UUID orderId) {
        orders.byId(orderId).filter(x -> x.tenantId().equals(tenantId)).ifPresent(o -> orders.cancel(o.id()));
    }

    /**
     * Function: credit
     *
     * Credits the order: in one transaction it moves it to COMPLETED and only whoever moves it inserts the credits and the
     * {@code ADDON_PACK} payment; the other path (webhook or return) does nothing. Afterwards it invalidates the cached entitlement.
     */
    private void credit(Order o, String captureId, int amountCents) {
        Pack pack = packs.byCode(o.packCode()).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        tx.executeWithoutResult(s -> {
            if (!orders.complete(o.id())) return;   // another path (webhook or return) already credited
            String reference = "PayPal " + (captureId == null ? o.paypalOrderId() : captureId);
            insertCredits(o.tenantId(), o.createdBy(), pack, "PAYPAL_ORDER", reference);
            payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), o.tenantId(), null, "ADDON_PACK", amountCents,
                    captureId == null ? "ORDER-" + o.paypalOrderId() : captureId, "COMPLETED", Instant.now(), null));
            log.info("Paquete {} acreditado a la institución {} (pedido {})", pack.code(), o.tenantId(), o.id());
        });
        entitlements.invalidate(o.tenantId());
    }

    /**
     * Function: insertCredits
     *
     * Units of the pack and its bonus (if it has one): the two {@code tenant_credit} rows that credit a purchase, the PayPal one and the
     * PagoPlux one.
     */
    private void insertCredits(UUID tenantId, UUID createdBy, Pack pack, String source, String reference) {
        credits.insert(new CreditStore.Credit(UUID.randomUUID(), tenantId, pack.kind(), pack.units(), source, reference, pack.name(), createdBy, Instant.now()));
        if (pack.bonusKind() != null && pack.bonusUnits() != null) {
            credits.insert(new CreditStore.Credit(UUID.randomUUID(), tenantId, pack.bonusKind(), pack.bonusUnits(), source, reference, pack.name() + " (bonificación)",
                    createdBy, Instant.now()));
        }
    }

    private record Fulfilled(UUID paymentId, boolean credited) { }

    /**
     * Function: normalizeCode
     *
     * Pack code as the client writes it: without spaces and in upper case (same as in {@link #checkout}).
     */
    static String normalizeCode(String code) { return code.trim().toUpperCase(Locale.ROOT); }

    /**
     * Function: fulfilExternal
     *
     * Credits a pack already paid with another provider (PagoPlux, spec 2026-11-18 §4.6 PACK): without a PayPal order
     * ({@code tenant_pack_order} is not used). In a single transaction it inserts the {@code billing_payment} {@code ADDON_PACK}
     * ({@code provider}, {@code external_ref}, null {@code paypal_sale_id}) and, only if that insert won, the {@code tenant_credit} rows
     * (units and bonus, like PayPal; origin and reference come from the provider, e.g. {@code PAGOPLUX <transaction id>}). The unique index
     * {@code (provider, external_ref)} decides the race: with two overlapping calls the second waits for the first and, on losing, returns
     * the existing payment ({@link PaymentStore#idByExternal}) without crediting again; {@code tenant_credit} has no unique key, which is
     * why the credit depends on having won. The pack is looked up by code even if it is no longer active (the money is received); an
     * unknown code throws 422 before writing anything. Any failure while crediting also rolls back the payment. The
     * {@link EntitlementService} cache is invalidated after commit, only if it was credited now. Returns the {@code billing_payment} id.
     *
     * Parameters:
     *
     *    tenantId    - Institution that paid.
     *    actor       - User who paid, if known.
     *    packCode    - Pack code.
     *    provider    - Charge provider (e.g. {@code PAGOPLUX}).
     *    externalRef - Provider reference (transaction id), the idempotency key together with the provider.
     *    amountCents - Amount charged, positive.
     *    paidAt      - Payment time; if null, now.
     *
     * Returns:
     *
     *    The {@code billing_payment} id, new or the one already recorded.
     *
     * Throws:
     *
     *    DomainException - 422 {@code VALIDATION} if the provider, reference or a positive amount is missing or the pack code is unknown.
     */
    public UUID fulfilExternal(UUID tenantId, UUID actor, String packCode, String provider, String externalRef, int amountCents, Instant paidAt) {
        if (provider == null || provider.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "provider");
        if (externalRef == null || externalRef.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "externalRef");
        if (amountCents <= 0) throw new DomainException(ErrorCode.VALIDATION, "amountCents");
        // The money was already charged: a pack deactivated after being quoted is credited anyway; only what could never have been quoted
        // is rejected.
        Pack pack = packs.byCode(packCode == null ? "" : normalizeCode(packCode)).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "packCode"));
        Instant paid = paidAt != null ? paidAt : Instant.now();
        String reference = provider + " " + externalRef;
        if (reference.length() > 100) reference = reference.substring(0, 100);   // tenant_credit.reference accepts 100
        String creditReference = reference;
        Fulfilled done = tx.execute(st -> {
            UUID paymentId = UUID.randomUUID();
            PaymentStore.Payment payment = new PaymentStore.Payment(paymentId, tenantId, null, "ADDON_PACK", amountCents, null, "COMPLETED", paid, null);
            if (!payments.insertExternalIfAbsent(payment, provider, externalRef)) {
                return new Fulfilled(payments.idByExternal(provider, externalRef).orElseThrow(), false);   // already recorded: no repeated effects
            }
            insertCredits(tenantId, actor, pack, provider, creditReference);
            log.info("Paquete {} acreditado a la institución {} ({} {})", pack.code(), tenantId, provider, externalRef);
            return new Fulfilled(paymentId, true);
        });
        if (done.credited()) entitlements.invalidate(tenantId);
        return done.paymentId();
    }

    static CreditKind kindOf(Pack p) { return p.kind(); }
}
