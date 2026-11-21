package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.PlatformBillingQueries;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class BillingDtos {
    private BillingDtos() { }

    public record PayPalView(List<SettingView> fields, String mode, boolean configured, boolean webhookConfigured, String webhookUrl) { }

    /** PUT parcial: no secreto en blanco = borrar; secreto en blanco u omitido = conservar; null = sin cambio. */
    public record PayPalUpdate(@Size(max = 16) String mode, @Size(max = 128) String clientId, @Size(max = 128) String clientSecret,
                               @Size(max = 32) String webhookId, @Size(max = 64) String productId) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (mode != null) m.put(SettingKeys.PAYPAL_MODE, mode.trim());
            if (clientId != null) m.put(SettingKeys.PAYPAL_CLIENT_ID, clientId.trim());
            if (clientSecret != null && !clientSecret.isBlank()) m.put(SettingKeys.PAYPAL_CLIENT_SECRET, clientSecret.trim());
            if (webhookId != null) m.put(SettingKeys.PAYPAL_WEBHOOK_ID, webhookId.trim());
            if (productId != null) m.put(SettingKeys.PAYPAL_PRODUCT_ID, productId.trim());
            return m;
        }
    }

    public record PayPalTestRequest(@Valid PayPalUpdate settings) { }
    public record PayPalTestResult(boolean ok, String message, long elapsedMs) { }
    public record WebhookRegistration(String webhookId, String url, boolean created) { }

    /** Cupos mensuales (v2): nulo = sin límite. {@code commissionPct} nulo = la comisión global de los ajustes. */
    public record PlanCreate(@NotBlank @Size(max = 32) String code, @NotBlank @Size(max = 80) String name, @NotNull PlanKind kind,
                             @Min(1) Integer maxUsers, @NotNull @Min(0) @Max(100_000_000) Integer monthlyPriceCents, Boolean annualAllowed,
                             Boolean active, @Min(0) Integer sortOrder, @Size(max = 500) String description,
                             @Min(0) Integer aiCallsMonth, @Min(0) Integer meetingMinutesMonth, @Min(0) Integer recordingMinutesMonth,
                             @Min(0) Integer transcriptionMinutesMonth, @Min(0) Integer videoGb, @Min(0) @Max(50) Integer commissionPct, Boolean customDomain) { }
    /** PATCH parcial: null = sin cambio. {@code unlimited} lista los cupos que pasan a «sin límite» (nombres de campo). */
    public record PlanUpdate(@Size(max = 80) String name, @Min(1) Integer maxUsers, @Min(0) @Max(100_000_000) Integer monthlyPriceCents,
                             Boolean annualAllowed, Boolean active, @Min(0) Integer sortOrder, @Size(max = 500) String description,
                             @Min(0) Integer aiCallsMonth, @Min(0) Integer meetingMinutesMonth, @Min(0) Integer recordingMinutesMonth,
                             @Min(0) Integer transcriptionMinutesMonth, @Min(0) Integer videoGb, @Min(0) @Max(50) Integer commissionPct, Boolean customDomain,
                             @Size(max = 7) List<@Pattern(regexp = "aiCallsMonth|meetingMinutesMonth|recordingMinutesMonth|transcriptionMinutesMonth|videoGb|commissionPct") String> unlimited) { }
    public record PlanView(UUID id, String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, int annualPriceCents,
                           boolean annualAllowed, boolean active, int sortOrder, String description, boolean paypalMonthlyReady, boolean paypalAnnualReady,
                           Integer aiCallsMonth, Integer meetingMinutesMonth, Integer recordingMinutesMonth, Integer transcriptionMinutesMonth, Integer videoGb,
                           Integer commissionPct, boolean customDomain) { }
    public record PublicPlans(List<PlanCatalogService.PriceView> plans, int annualDiscountPct, int annualFreeMonths, String salesContactUrl, List<PackView> packs) { }
    public record BillingSettingsView(int annualDiscountPct, int annualFreeMonths, int graceDays, String salesContactUrl, int withdrawalCommissionPct, long withdrawalMinCents,
                                      String contactEmail, int holdDays) { }
    /** PUT parcial: null = sin cambio; texto vacío en {@code salesContactUrl}/{@code contactEmail} = borrar el ajuste. */
    public record BillingSettingsUpdate(@Min(0) @Max(90) Integer annualDiscountPct, @Min(0) @Max(30) Integer graceDays,
                                        @Size(max = 300) String salesContactUrl, @Min(0) @Max(50) Integer withdrawalCommissionPct,
                                        @Min(100) @Max(10_000_000) Long withdrawalMinCents, @Size(max = 254) String contactEmail,
                                        @Min(0) @Max(180) Integer holdDays, @Min(0) @Max(6) Integer annualFreeMonths) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (annualDiscountPct != null) m.put(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, annualDiscountPct.toString());
            if (graceDays != null) m.put(SettingKeys.BILLING_GRACE_DAYS, graceDays.toString());
            if (salesContactUrl != null) m.put(SettingKeys.BILLING_SALES_CONTACT_URL, salesContactUrl.trim());
            if (withdrawalCommissionPct != null) m.put(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, withdrawalCommissionPct.toString());
            if (withdrawalMinCents != null) m.put(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, withdrawalMinCents.toString());
            if (contactEmail != null) m.put(SettingKeys.BILLING_CONTACT_EMAIL, contactEmail.trim());
            if (holdDays != null) m.put(SettingKeys.BILLING_HOLD_DAYS, holdDays.toString());
            if (annualFreeMonths != null) m.put(SettingKeys.BILLING_ANNUAL_FREE_MONTHS, annualFreeMonths.toString());
            return m;
        }
    }

    // ---- «Plan y pagos» de la institución (spec §11)
    /** Con los datos de la baja (spec §4.6), nulos si no se pidió o si se marcó antes de registrarla. */
    public record SubscriptionView(UUID id, String planCode, String planName, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                                   Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd, boolean cancelAtPeriodEnd,
                                   Instant cancelRequestedAt, CancelOrigin cancelOrigin, String cancelReasonCode, String cancelReasonText) { }
    public record PaymentView(UUID id, int amountCents, String status, Instant paidAt, String planCode) { }
    public record BillingOverview(Entitlement entitlement, SubscriptionView current, SubscriptionView scheduled, SubscriptionView pending, List<PlanCatalogService.PriceView> plans,
                                  int annualDiscountPct, String salesContactUrl, List<PaymentView> payments, boolean paypalConfigured,
                                  int annualFreeMonths, List<PackView> packs, List<CreditView> credits, boolean keepAvailable,
                                  boolean pagoPluxEnabled) { }
    /** Motivo opcional de la baja del plan (spec §4.6); el cuerpo entero es opcional. */
    public record PlanCancelRequest(String reasonCode, String reasonText) { }
    /** Paquete comprable (ADR-0101 §3): unidades del tipo principal y, si lo hay, la bonificación. */
    public record PackView(String code, String name, CreditKind kind, int units, CreditKind bonusKind, Integer bonusUnits, int priceCents, boolean active, int sortOrder) { }
    public record PackUpsert(@NotBlank @Size(max = 32) String code, @NotBlank @Size(max = 80) String name, @NotNull CreditKind kind, @NotNull @Min(1) Integer units,
                             CreditKind bonusKind, @Min(1) Integer bonusUnits, @NotNull @Min(1) @Max(100_000_000) Integer priceCents, Boolean active, @Min(0) Integer sortOrder) { }
    public record CreditView(UUID id, CreditKind kind, int units, String source, String reference, String note, Instant createdAt) { }
    public record PackCheckoutResponse(UUID orderId, String approveUrl) { }
    public record PackReturnRequest(@NotNull UUID orderId) { }
    // ---- exención y créditos manuales (ADR-0103, ADR-0101)
    public record ExemptionUpdate(@NotNull Boolean exempt, @Size(max = 500) String note) { }
    public record CreditGrant(@NotNull CreditKind kind, @NotNull @Min(1) @Max(1_000_000) Integer units, @Size(max = 500) String note) { }
    public record CheckoutRequest(@NotBlank @Size(max = 32) String planCode, @NotNull SubscriptionPeriod period) { }
    public record CheckoutResponse(UUID subscriptionId, String approveUrl) { }
    /** Previsualización del cambio: si es subida, el crédito que se descuenta en días (0 si se cobra ahora) y la fecha del primer cobro. */
    public record ChangePreviewView(boolean upgrade, long creditCents, Instant firstChargeAt) { }
    public record ReturnRequest(@NotNull UUID subscriptionId) { }
    /**
     * Medio de pago del checkout único (spec 2026-11-21 §5.2): {@code provider} {@code PAGOPLUX|PAYPAL}; si no está disponible, {@code reason}
     * ({@code PAYPAL_ACTIVE}, {@code PAGOPLUX_OTHER_PLAN}, {@code PAGOPLUX_PREPAID} con {@code periodEnd} o {@code SCHEDULED_CHANGE}).
     */
    public record CheckoutMethod(String provider, boolean available, String reason, Instant periodEnd) { }
    /** Lo que se compra (referencia canónica, nombre, precio del catálogo en USD) y los medios configurados, PagoPlux primero. */
    public record CheckoutOptions(String purpose, String ref, String title, int amountCents, String currency, boolean taxIncluded,
                                  PackView pack, PlanCatalogService.PriceView plan, SubscriptionPeriod period, List<CheckoutMethod> methods) { }

    // ---- cupones (spec §9)
    /** {@code grantDays} opcional: el cupón regala ese número de días en lugar de un periodo del plan (ADR-0102). */
    public record CouponCreate(@Size(max = 24) String code, @NotBlank @Size(max = 32) String planCode, @NotNull SubscriptionPeriod period,
                               @NotNull @Min(1) @Max(100000) Integer maxRedemptions, Instant expiresAt, @Size(max = 500) String note,
                               @Min(1) @Max(730) Integer grantDays) { }
    public record CouponUpdate(Boolean active, Instant expiresAt, Boolean clearExpiry, @Min(1) @Max(100000) Integer maxRedemptions, @Size(max = 500) String note) { }
    public record CouponView(UUID id, String code, String planCode, SubscriptionPeriod period, int maxRedemptions, int redeemedCount, Instant expiresAt,
                             boolean active, String note, Instant createdAt, Integer grantDays, String recipientEmail, Instant sentAt, UUID batchId) { }
    /**
     * Envío por lote (ADR-0102): un cupón de un solo uso por correo, todos del mismo plan y duración, con un mensaje opcional del superadmin
     * que va en el cuerpo del correo. Hasta 200 correos por envío.
     */
    public record CouponBatchSend(@NotNull @Size(min = 1, max = 200) List<@Size(max = 254) String> emails,
                                  @NotBlank @Size(max = 32) String planCode, @NotNull SubscriptionPeriod period, @Min(1) @Max(730) Integer grantDays,
                                  Instant expiresAt, @Size(max = 500) String note, @Size(max = 1000) String message, @Pattern(regexp = "es|en") String locale) { }
    public record CouponResend(@Size(max = 1000) String message, @Pattern(regexp = "es|en") String locale) { }
    public record CouponBatchResult(UUID batchId, int created, int sent, List<String> failed, List<String> invalid, List<CouponView> coupons) { }
    public record CouponRedeemRequest(@NotBlank @Size(max = 64) String code) { }

    // ---- portal: suscripciones por institución, suscripción manual y pagos (spec §6.6, §11)
    public record ManualSubscription(@NotBlank @Size(max = 32) String planCode, @NotNull SubscriptionPeriod period, @NotNull Instant periodEnd,
                                     @Size(max = 500) String note) { }
    public record TenantSubscriptionRow(PlatformBillingQueries.TenantRow tenant, int usedUsers, boolean exempt) { }
    /** Vista de la suscripción para el portal: añade la nota interna (p. ej. la factura de una suscripción manual), que la institución no ve. */
    public record PlatformSubscriptionView(UUID id, String planCode, String planName, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                                           Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, String note,
                                           Instant cancelRequestedAt, CancelOrigin cancelOrigin, String cancelReasonCode, String cancelReasonText) { }
    public record TenantBillingDetail(TenantSubscriptionRow tenant, PlatformSubscriptionView current, PlatformSubscriptionView scheduled,
                                      List<PlatformSubscriptionView> history, List<PlatformBillingQueries.PaymentRow> payments,
                                      Entitlement entitlement, String exemptionNote, List<CreditView> credits) { }
}
