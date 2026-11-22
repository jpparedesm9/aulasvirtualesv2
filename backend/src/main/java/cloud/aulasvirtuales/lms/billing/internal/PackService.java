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
 * Compra de paquetes (ADR-0101 §3) con PayPal Orders v2: se crea un pedido con el importe del paquete, la institución lo aprueba en PayPal,
 * y al volver (o por el webhook {@code PAYMENT.CAPTURE.COMPLETED}, lo que llegue antes) se captura y se acreditan las unidades. La
 * acreditación es idempotente: la fila del pedido pasa a COMPLETED una sola vez y solo quien la pasa inserta los créditos y el pago.
 */
@Service
public class PackService {

    private static final Logger log = LoggerFactory.getLogger(PackService.class);
    public static final String CUSTOM_PREFIX = "pack:";

    /**
     * Class: Checkout
     *
     * El pedido creado y el enlace de PayPal donde la institución lo aprueba.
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
     * Crea en PayPal Orders v2 el pedido con el importe del catálogo y lo guarda como CREATED.
     *
     * Parameters:
     *
     *    tenantId - Institución que compra.
     *    actor    - Usuario que compra.
     *    packCode - Código del paquete, sin importar mayúsculas ni espacios.
     *
     * Returns:
     *
     *    El id del pedido y el enlace de aprobación.
     *
     * Throws:
     *
     *    DomainException - {@code PACK_NOT_FOUND} si no existe o está inactivo; {@code PAYPAL_NOT_CONFIGURED}; {@code PAYPAL_ERROR} si PayPal
     *    no devuelve enlace de aprobación.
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
     * Retorno de PayPal: captura el pedido si hace falta y acredita. {@code false} si PayPal aún no lo da por pagado.
     *
     * Parameters:
     *
     *    tenantId - Institución del solicitante.
     *    orderId  - Pedido que volvió de PayPal.
     *
     * Returns:
     *
     *    Verdadero si el pedido quedó acreditado.
     *
     * Throws:
     *
     *    DomainException - 404 si el pedido no existe o es de otra institución.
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
                remote = paypal.getOrder(c, o.paypalOrderId());   // ya capturado por el webhook u otro retorno: se relee
            }
        }
        if (!"COMPLETED".equals(remote.status())) return false;
        credit(o, remote.captureId(), remote.amountCents() == null ? o.amountCents() : remote.amountCents());
        return true;
    }

    /**
     * Function: onCaptureCompleted
     *
     * Webhook {@code PAYMENT.CAPTURE.COMPLETED} cuyo {@code custom_id} es {@code pack:} más el id del pedido: acredita si no se hizo ya.
     *
     * Parameters:
     *
     *    customId    - {@code custom_id} de la captura.
     *    captureId   - Id de la captura en PayPal.
     *    amountCents - Importe capturado; si es nulo se usa el del pedido.
     *
     * Returns:
     *
     *    La nota para el evento: {@code null} si se acreditó (o ya estaba), «unknown capture» si la captura no es de un paquete nuestro,
     *    «unknown pack order» si el pedido no existe.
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
     * Cancela el pedido de la institución, si existe y es suyo.
     */
    public void cancel(UUID tenantId, UUID orderId) {
        orders.byId(orderId).filter(x -> x.tenantId().equals(tenantId)).ifPresent(o -> orders.cancel(o.id()));
    }

    /**
     * Function: credit
     *
     * Acredita el pedido: en una transacción lo pasa a COMPLETED y solo quien lo pasa inserta los créditos y el pago {@code ADDON_PACK}; el
     * otro camino (webhook o retorno) no hace nada. Después invalida el derecho en caché.
     */
    private void credit(Order o, String captureId, int amountCents) {
        Pack pack = packs.byCode(o.packCode()).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        tx.executeWithoutResult(s -> {
            if (!orders.complete(o.id())) return;   // otro camino (webhook o retorno) ya acreditó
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
     * Unidades del paquete y su bonificación (si la tiene): las dos filas de {@code tenant_credit} que acreditan una compra, la de PayPal y la de PagoPlux.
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
     * Código de paquete como lo escribe el cliente: sin espacios y en mayúsculas (igual que en {@link #checkout}).
     */
    static String normalizeCode(String code) { return code.trim().toUpperCase(Locale.ROOT); }

    /**
     * Function: fulfilExternal
     *
     * Acredita un paquete ya pagado con otro proveedor (PagoPlux, spec 2026-11-18 §4.6 PACK): sin pedido de PayPal ({@code tenant_pack_order}
     * no se usa). En una sola transacción inserta el {@code billing_payment} {@code ADDON_PACK} ({@code provider}, {@code external_ref},
     * {@code paypal_sale_id} nulo) y, solo si esa inserción ganó, las filas de {@code tenant_credit} (unidades y bonificación, como PayPal;
     * origen y referencia salen del proveedor, p. ej. {@code PAGOPLUX <id de transacción>}). El índice único {@code (provider, external_ref)}
     * decide la carrera: con dos llamadas solapadas la segunda espera a la primera y, al perder, devuelve el pago existente
     * ({@link PaymentStore#idByExternal}) sin acreditar de nuevo; {@code tenant_credit} no tiene clave única, por eso el crédito depende de
     * haber ganado. El paquete se busca por código aunque ya no esté activo (el dinero está recibido); un código desconocido lanza 422
     * antes de escribir nada. Cualquier fallo al acreditar deshace también el pago. La caché de {@link EntitlementService} se invalida tras
     * confirmar, solo si se acreditó ahora. Devuelve el id del {@code billing_payment}.
     *
     * Parameters:
     *
     *    tenantId    - Institución que pagó.
     *    actor       - Usuario que pagó, si se conoce.
     *    packCode    - Código del paquete.
     *    provider    - Proveedor del cobro (p. ej. {@code PAGOPLUX}).
     *    externalRef - Referencia del proveedor (id de transacción), la clave de idempotencia junto con el proveedor.
     *    amountCents - Importe cobrado, positivo.
     *    paidAt      - Hora del pago; si es nula, ahora.
     *
     * Returns:
     *
     *    El id del {@code billing_payment}, nuevo o el ya registrado.
     *
     * Throws:
     *
     *    DomainException - 422 {@code VALIDATION} si falta proveedor, referencia, importe positivo o el código del paquete es desconocido.
     */
    public UUID fulfilExternal(UUID tenantId, UUID actor, String packCode, String provider, String externalRef, int amountCents, Instant paidAt) {
        if (provider == null || provider.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "provider");
        if (externalRef == null || externalRef.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "externalRef");
        if (amountCents <= 0) throw new DomainException(ErrorCode.VALIDATION, "amountCents");
        // El dinero ya se cobró: un paquete desactivado después de cotizar se acredita igual; solo se rechaza lo que nunca pudo cotizarse.
        Pack pack = packs.byCode(packCode == null ? "" : normalizeCode(packCode)).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "packCode"));
        Instant paid = paidAt != null ? paidAt : Instant.now();
        String reference = provider + " " + externalRef;
        if (reference.length() > 100) reference = reference.substring(0, 100);   // tenant_credit.reference admite 100
        String creditReference = reference;
        Fulfilled done = tx.execute(st -> {
            UUID paymentId = UUID.randomUUID();
            PaymentStore.Payment payment = new PaymentStore.Payment(paymentId, tenantId, null, "ADDON_PACK", amountCents, null, "COMPLETED", paid, null);
            if (!payments.insertExternalIfAbsent(payment, provider, externalRef)) {
                return new Fulfilled(payments.idByExternal(provider, externalRef).orElseThrow(), false);   // ya asentado: sin repetir efectos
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
