package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** {@link PayPalGateway} sobre el cliente de A. El producto de PayPal es el común de la plataforma ({@link PlanCatalogService#productId}). */
@Component
class PayPalGatewayImpl implements PayPalGateway {

    private static final Logger log = LoggerFactory.getLogger(PayPalGatewayImpl.class);
    private static final int MAX_PLAN_NAME = 127;
    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PlanCatalogService catalog;

    PayPalGatewayImpl(PayPalClient paypal, PayPalConfigProvider config, PlanCatalogService catalog) {
        this.paypal = paypal;
        this.config = config;
        this.catalog = catalog;
    }

    @Override
    public boolean configured() { return config.current().configured(); }

    @Override
    public String createMonthlyPlan(String name, int priceCents) {
        if (priceCents <= 0) throw new IllegalArgumentException("priceCents debe ser > 0");
        PayPalConfig c = requireConfigured();
        String safe = name.length() > MAX_PLAN_NAME ? name.substring(0, MAX_PLAN_NAME) : name;
        return paypal.createPlan(c, catalog.productId(c), safe, priceCents, "MONTH");
    }

    @Override
    public RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl) {
        return createSubscription(planId, customId, null, returnUrl, cancelUrl);
    }

    @Override
    public RemoteSubscription createSubscription(String planId, String customId, Instant startTime, String returnUrl, String cancelUrl) {
        return view(paypal.createSubscription(requireConfigured(), planId, customId, startTime, returnUrl, cancelUrl));
    }

    /** Solo un reembolso {@code completed} o {@code pending} (PayPal lo aceptó) cuenta como hecho; uno fallido o cancelado es un fallo. */
    @Override
    public RefundResult refundSale(String saleId, String idempotencyKey) {
        PayPalClient.Refund r = paypal.refundSale(requireConfigured(), saleId, idempotencyKey);
        String state = r.state() == null ? "" : r.state().toLowerCase(Locale.ROOT);
        if (!state.equals("completed") && !state.equals("pending")) {
            log.warn("PayPal refundSale: reembolso {} en estado «{}», no se da por hecho", r.id(), r.state());
            throw new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("op", "refundSale").withProperty("refundState", state);
        }
        return new RefundResult(r.id(), r.amountCents());
    }

    @Override
    public RemoteSubscription getSubscription(String id) { return view(paypal.getSubscription(requireConfigured(), id)); }

    @Override
    public void cancelSubscription(String id, String reason) { paypal.cancelSubscription(requireConfigured(), id, reason); }

    private PayPalConfig requireConfigured() {
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        return c;
    }

    private static RemoteSubscription view(PayPalClient.Subscription s) {
        return new RemoteSubscription(s.id(), s.status(), s.approveUrl(), s.startTime(), s.nextBillingTime(), s.planId());
    }
}
