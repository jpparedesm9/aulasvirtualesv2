package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PayPalTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Base de las pruebas de cobros: provisiona instituciones y cupones y los borra al terminar (el borrado de la institución arrastra
 * sus suscripciones y pagos en cascada) porque las tablas de cobros son globales y los barridos cuentan filas de toda la base.
 * Fuerza {@code app.billing.enforce-plan=true} (un único contexto de Spring para todas las pruebas de cobros; el perfil de test lo
 * desactiva para el resto de la suite). Cada prueba parte de una institución {@link #t} con su admin, PayPal apuntando a
 * {@link FakePayPal} y un token de plataforma ({@link #root}) para el portal.
 */
@TestPropertySource(properties = "app.billing.enforce-plan=true")
public abstract class BillingTestSupport extends AbstractIntegrationTest {

    protected static final String PLATFORM_HOST = "aulasvirtuales.cloud";

    @Autowired protected MockMvcTester mvc;
    @Autowired protected TestFixtures fixtures;
    @Autowired protected DataSource dataSource;
    @Autowired protected Environment env;
    @Autowired protected PlatformSettings settings;
    @Autowired protected SubscriptionStore subs;
    @Autowired protected BillingPlanStore plans;
    @Autowired protected EntitlementService entitlementService;

    protected TestFixtures.ProvisionedTenant t;
    protected TenantApi api;
    protected TenantApi platform;
    protected String admin;
    protected String root;
    protected UUID rootId;

    private final List<UUID> tenants = new ArrayList<>();
    private final List<UUID> coupons = new ArrayList<>();

    @BeforeEach
    void setUpBilling() {
        FakePayPal.get().reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        PayPalTestSettings.configure(settings, rootId);
        t = provision("bill");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        platform = new TenantApi(mvc, PLATFORM_HOST);
        root = platform.login("root@aulasvirtuales.cloud", "RootPassw0rd!");
    }

    @AfterEach
    void tearDownBilling() { PayPalTestSettings.clear(settings, rootId); }

    @AfterEach
    void cleanUpBilling() {
        for (UUID id : tenants) superuser("DELETE FROM tenant WHERE id = '" + id + "'");
        for (UUID id : coupons) superuser("DELETE FROM billing_coupon WHERE id = '" + id + "'");
        tenants.clear();
        coupons.clear();
    }

    protected TestFixtures.ProvisionedTenant provision(String prefix) {
        TestFixtures.ProvisionedTenant p = fixtures.provision(prefix);
        tenants.add(p.tenantId());
        return p;
    }

    /** Cupón de prueba (activo, 1 canje) del plan indicado; las suscripciones COUPON exigen {@code coupon_id}. */
    protected UUID coupon(UUID planId) {
        UUID id = UUID.randomUUID();
        String code = UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
        superuser("INSERT INTO billing_coupon (id, code, plan_id, period, created_by) VALUES ('%s', '%s', '%s', 'MONTHLY', '%s')"
                .formatted(id, code, planId, BunnyTestSettings.rootId(dataSource)));
        coupons.add(id);
        return id;
    }

    /** Registra un cupón creado por la API para borrarlo al terminar (después de las instituciones, que arrastran sus canjes). */
    protected void trackCoupon(UUID id) { coupons.add(id); }
    /** Registra una institución creada fuera de {@link #provision} (p. ej. por el registro público) para borrarla al terminar. */
    protected void trackTenant(UUID id) { tenants.add(id); }

    /** Plan Comunidad vigente (MANUAL, 30 días) para la institución: habilita la venta de membresías (cobros B). */
    protected void grantCommunity(UUID tenantId) { grantPlan(tenantId, "COMMUNITY"); }

    /** Plan vigente (MANUAL, 30 días) del código indicado; las suscripciones abiertas anteriores conviene vencerlas antes ({@link #revokePlans}). */
    protected void grantPlan(UUID tenantId, String code) {
        Instant now = Instant.now();
        subs.insert(new SubscriptionStore.Sub(UUID.randomUUID(), tenantId, plans.byCode(code).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.MANUAL, SubscriptionStatus.ACTIVE, null, now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(30)),
                false, null, null, null, "prueba cobros B", null, now, now));
        entitlementService.invalidate(tenantId);
    }

    /**
     * Suscripción PAYPAL ACTIVE de la institución {@link #t} insertada a mano (sin llamar a PayPal), con el periodo {@code [effectiveFrom,
     * periodEnd)}: con {@code effectiveFrom} en el pasado es la vigente; en el futuro, un cambio ya aprobado (programado).
     */
    protected SubscriptionStore.Sub activePayPal(String code, Instant effectiveFrom, Instant periodEnd) {
        Instant now = Instant.now();
        SubscriptionStore.Sub s = new SubscriptionStore.Sub(UUID.randomUUID(), t.tenantId(), plans.byCode(code).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.PAYPAL, SubscriptionStatus.ACTIVE, "I-TEST-" + UUID.randomUUID(), effectiveFrom, effectiveFrom, periodEnd,
                false, null, null, null, null, null, now, now);
        subs.insert(s);
        entitlementService.invalidate(t.tenantId());
        return s;
    }

    /** Prepago PAGOPLUX ACTIVE de la institución {@link #t} insertado a mano, vigente hasta {@code periodEnd}. */
    protected SubscriptionStore.Sub activePrepaid(String code, Instant periodEnd) {
        Instant now = Instant.now();
        SubscriptionStore.Sub s = new SubscriptionStore.Sub(UUID.randomUUID(), t.tenantId(), plans.byCode(code).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.PAGOPLUX, SubscriptionStatus.ACTIVE, null, now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)), periodEnd,
                false, null, null, null, "PagoPlux prueba", null, now, now);
        subs.insert(s);
        entitlementService.invalidate(t.tenantId());
        return s;
    }

    /** Vence al instante las suscripciones abiertas de la institución: vuelve al plan FREE (sin venta). */
    protected void revokePlans(UUID tenantId) {
        superuser("UPDATE tenant_subscription SET status = 'EXPIRED' WHERE tenant_id = '" + tenantId + "' AND status IN ('PENDING','ACTIVE','PAST_DUE')");
        entitlementService.invalidate(tenantId);
    }

    protected MvcTestResult platformGet(String uri) { return platform.get(root, uri); }

    protected MvcTestResult platformPost(String uri, String json) { return platform.post(root, uri, json); }

    protected MvcTestResult platformPut(String uri, String json) { return platform.put(root, uri, json); }

    protected MvcTestResult platformPatch(String uri, String json) { return platform.patch(root, uri, json); }

    protected MvcTestResult platformDelete(String uri) { return platform.delete(root, uri); }

    /** Una consulta escalar con el superusuario (sin RLS), para tablas con aislamiento por institución como {@code notification}. */
    protected long superuserCount(String sql) {
        try (Connection c = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); Statement st = c.createStatement(); var rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    protected void superuser(String... statements) {
        try (Connection c = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); Statement st = c.createStatement()) {
            for (String sql : statements) st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
