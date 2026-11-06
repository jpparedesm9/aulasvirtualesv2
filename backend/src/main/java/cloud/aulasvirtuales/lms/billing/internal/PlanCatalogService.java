package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanUpdate;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Precios (anual derivado), creación perezosa de producto y planes en PayPal, y administración de planes (spec §5, §11). */
@Service
public class PlanCatalogService {

    /** Precio y cupos de un plan tal como los ven la landing y la institución (cupos nulos = sin límite). */
    public record PriceView(String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, int annualPriceCents,
                            boolean annualAllowed, boolean active, String description, Integer aiCallsMonth, Integer meetingMinutesMonth,
                            Integer recordingMinutesMonth, Integer transcriptionMinutesMonth, Integer videoGb, int commissionPct, boolean customDomain) { }

    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,31}$");
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final PlatformSettings platformSettings;
    private final PayPalClient paypal;
    private final JdbcClient jdbc;
    /** El producto de PayPal se crea y se guarda en su propia transacción: sobrevive a un fallo posterior al crear el plan. */
    private final TransactionTemplate productTx;

    PlanCatalogService(BillingPlanStore plans, BillingSettings settings, PlatformSettings platformSettings, PayPalClient paypal, JdbcTemplate template,
                       PlatformTransactionManager txManager) {
        this.productTx = new TransactionTemplate(txManager);
        this.productTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.plans = plans;
        this.settings = settings;
        this.platformSettings = platformSettings;
        this.paypal = paypal;
        this.jdbc = JdbcClient.create(template);
    }

    public PriceView view(Plan p) {
        BillingPlanStore.Quotas q = p.quotas();
        return new PriceView(p.code(), p.name(), p.kind(), p.maxUsers(), p.monthlyPriceCents(), settings.annualPriceCents(p.monthlyPriceCents()),
                p.annualAllowed(), p.active(), p.description(), q.aiCallsMonth(), q.meetingMinutesMonth(), q.recordingMinutesMonth(), q.transcriptionMinutesMonth(),
                q.videoGb(), q.commissionPct() == null ? settings.withdrawalCommissionPct() : q.commissionPct(), q.customDomain());
    }

    public List<PriceView> publicPlans() { return plans.all().stream().filter(Plan::active).map(this::view).toList(); }
    public List<PriceView> allPlans() { return plans.all().stream().map(this::view).toList(); }
    public Optional<Plan> activeByCode(String code) { return plans.byCode(code).filter(Plan::active); }

    public int priceCents(Plan p, SubscriptionPeriod period) {
        return period == SubscriptionPeriod.ANNUAL ? settings.annualPriceCents(p.monthlyPriceCents()) : p.monthlyPriceCents();
    }

    /** Id del plan en PayPal para (plan, periodo); lo crea si falta, con bloqueo por plan para que dos réplicas no creen dos. */
    @Transactional
    public String paypalPlanId(PayPalConfig c, Plan plan, SubscriptionPeriod period) {
        plans.lock(plan.id());
        Plan fresh = plans.byId(plan.id()).orElseThrow();
        String existing = period == SubscriptionPeriod.ANNUAL ? fresh.paypalPlanAnnualId() : fresh.paypalPlanMonthlyId();
        if (existing != null) return existing;
        platformSettings.fresh();   // bajo el bloqueo: el descuento vigente, no uno cacheado antes de una edición concurrente
        String productId = productId(c);
        String name = "Aulas Virtuales · " + fresh.name() + (period == SubscriptionPeriod.ANNUAL ? " (anual)" : " (mensual)");
        String id = paypal.createPlan(c, productId, name, priceCents(fresh, period), period == SubscriptionPeriod.ANNUAL ? "YEAR" : "MONTH");
        plans.setPayPalPlanId(fresh.id(), period == SubscriptionPeriod.ANNUAL, id);
        return id;
    }

    /**
     * Id del producto de PayPal. {@code c} lo leyó quien llama antes de cualquier bloqueo y puede estar viejo: bajo un bloqueo global se
     * relee (sin caché) y solo si sigue vacío se crea, de modo que dos planes o dos periodos nunca crean dos productos. Se guarda en
     * su propia transacción (REQUIRES_NEW) para que un fallo posterior del plan no deje el producto huérfano.
     */
    String productId(PayPalConfig c) {
        if (c.productId() != null && !c.productId().isBlank()) return c.productId();
        return productTx.execute(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:paypal-product', 0))").query().singleRow();
            String current = platformSettings.fresh().values().get(SettingKeys.PAYPAL_PRODUCT_ID);
            if (current != null && !current.isBlank()) return current;
            String id = paypal.createProduct(c, "Aulas Virtuales");
            platformSettings.update(systemActor(), Map.of(SettingKeys.PAYPAL_PRODUCT_ID, id));
            return id;
        });
    }

    /**
     * {@code platform_setting.updated_by} referencia a {@code platform_user} y la creación perezosa ocurre en la app pública (sin principal de
     * plataforma): escribe el primer administrador de plataforma. Sin ninguno, nadie pudo haber configurado PayPal.
     */
    private UUID systemActor() {
        return jdbc.sql("SELECT id FROM platform_user ORDER BY created_at, id LIMIT 1").query(UUID.class).optional()
                .orElseThrow(() -> new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED));
    }

    @Transactional
    public Plan create(PlanCreate in) {
        if (in.code() == null || !CODE.matcher(in.code()).matches()) throw new DomainException(ErrorCode.VALIDATION, "code");
        if (in.kind() == PlanKind.FREE) throw new DomainException(ErrorCode.VALIDATION, "kind: ya existe el plan gratuito");
        if (in.kind() == PlanKind.COMMUNITY && in.maxUsers() != null) throw new DomainException(ErrorCode.VALIDATION, "maxUsers: Comunidad no tiene tope");
        if (in.kind() == PlanKind.TIERED && (in.maxUsers() == null || in.maxUsers() < 1)) throw new DomainException(ErrorCode.VALIDATION, "maxUsers");
        if (plans.byCode(in.code()).isPresent()) throw new DomainException(ErrorCode.CONFLICT);
        Plan p = new Plan(UUID.randomUUID(), in.code(), in.name().trim(), in.kind(), in.maxUsers(), in.monthlyPriceCents(),
                in.annualAllowed() == null || in.annualAllowed(), in.active() != null && in.active(), in.sortOrder() == null ? 100 : in.sortOrder(),
                in.description(), null, null, new BillingPlanStore.Quotas(in.aiCallsMonth(), in.meetingMinutesMonth(), in.recordingMinutesMonth(), in.transcriptionMinutesMonth(),
                in.videoGb(), in.commissionPct(), Boolean.TRUE.equals(in.customDomain())));
        plans.insert(p);
        return p;
    }

    @Transactional
    public Plan update(UUID id, PlanUpdate in) {
        plans.lock(id);   // el mismo bloqueo que paypalPlanId: un plan de PayPal con precio viejo no puede escribirse tras el reinicio
        Plan p = plans.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (in.name() != null && in.name().isBlank()) throw new DomainException(ErrorCode.VALIDATION, "name");   // si no, el CHECK de la base lo rechaza como conflicto
        if (p.kind() == PlanKind.FREE && Boolean.FALSE.equals(in.active())) throw new DomainException(ErrorCode.VALIDATION, "active: el plan gratuito no se desactiva");
        if (p.kind() == PlanKind.FREE && in.monthlyPriceCents() != null && in.monthlyPriceCents() != 0) throw new DomainException(ErrorCode.VALIDATION, "monthlyPriceCents: el plan gratuito vale 0");
        Integer maxUsers = in.maxUsers() != null ? in.maxUsers() : p.maxUsers();
        if (p.kind() == PlanKind.COMMUNITY) maxUsers = null;
        if (p.kind() != PlanKind.COMMUNITY && (maxUsers == null || maxUsers < 1)) throw new DomainException(ErrorCode.VALIDATION, "maxUsers");
        int price = in.monthlyPriceCents() != null ? in.monthlyPriceCents() : p.monthlyPriceCents();
        BillingPlanStore.Quotas q = p.quotas();
        // Cupos: null = sin cambio; para quitar un límite se envía el marcador «unlimited» de la lista correspondiente.
        BillingPlanStore.Quotas quotas = new BillingPlanStore.Quotas(quota(in.aiCallsMonth(), in.unlimited(), "aiCallsMonth", q.aiCallsMonth()),
                quota(in.meetingMinutesMonth(), in.unlimited(), "meetingMinutesMonth", q.meetingMinutesMonth()),
                quota(in.recordingMinutesMonth(), in.unlimited(), "recordingMinutesMonth", q.recordingMinutesMonth()),
                quota(in.transcriptionMinutesMonth(), in.unlimited(), "transcriptionMinutesMonth", q.transcriptionMinutesMonth()),
                quota(in.videoGb(), in.unlimited(), "videoGb", q.videoGb()),
                quota(in.commissionPct(), in.unlimited(), "commissionPct", q.commissionPct()),
                in.customDomain() != null ? in.customDomain() : q.customDomain());
        Plan updated = new Plan(p.id(), p.code(), in.name() != null ? in.name().trim() : p.name(), p.kind(), maxUsers, price,
                in.annualAllowed() != null ? in.annualAllowed() : p.annualAllowed(), in.active() != null ? in.active() : p.active(),
                in.sortOrder() != null ? in.sortOrder() : p.sortOrder(), in.description() != null ? in.description() : p.description(),
                p.paypalPlanMonthlyId(), p.paypalPlanAnnualId(), quotas);
        plans.update(updated, price != p.monthlyPriceCents());
        return plans.byId(id).orElseThrow();
    }

    private static Integer quota(Integer in, java.util.List<String> unlimited, String field, Integer current) {
        if (unlimited != null && unlimited.contains(field)) return null;
        return in != null ? in : current;
    }

    /** Ajustes `billing.*`; cambiar el descuento anual (o los meses gratis) invalida los planes anuales de PayPal (spec §5). */
    @Transactional
    public void updateSettings(UUID actor, Map<String, String> values) {
        values.forEach(platformSettings::validate);
        // todos los planes, en orden fijo (sin interbloqueos), antes de comparar y de borrar los ids anuales de PayPal
        plans.all().stream().map(Plan::id).sorted().forEach(plans::lock);
        platformSettings.fresh();
        boolean discountChanged = (values.containsKey(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT)
                && !values.get(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT).equals(String.valueOf(settings.annualDiscountPct())))
                || (values.containsKey(SettingKeys.BILLING_ANNUAL_FREE_MONTHS)
                && !values.get(SettingKeys.BILLING_ANNUAL_FREE_MONTHS).equals(String.valueOf(settings.annualFreeMonths())));
        platformSettings.update(actor, values);
        if (discountChanged) plans.clearAnnualPayPalIds();
    }
}
