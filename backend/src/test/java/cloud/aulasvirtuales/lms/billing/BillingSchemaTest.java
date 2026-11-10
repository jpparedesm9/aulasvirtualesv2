package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class BillingSchemaTest extends AbstractIntegrationTest {

    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired SubscriptionStore subs;
    @Autowired BillingPlanStore plans;

    /** Instituciones creadas por la prueba; se borran al terminar (en cascada) porque las pruebas de migración cuentan filas globales. */
    final List<UUID> tenants = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (UUID id : tenants) superuser("DELETE FROM tenant WHERE id = '" + id + "'");
    }

    TestFixtures.ProvisionedTenant provision(String prefix) {
        TestFixtures.ProvisionedTenant p = fixtures.provision(prefix);
        tenants.add(p.tenantId());
        return p;
    }

    Connection superuserConnection() throws SQLException {
        return DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"));
    }

    void superuser(String... statements) {
        try (Connection c = superuserConnection(); Statement st = c.createStatement()) {
            for (String sql : statements) st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    int superuserCount(String sql, Object... args) {
        try (Connection c = superuserConnection(); var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void seedsThePlanLadderV2WithLegacyPlansHidden() {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        List<String> codes = jdbc.sql("SELECT code FROM billing_plan ORDER BY sort_order").query(String.class).list();
        assertThat(codes).containsExactly("FREE", "BASIC", "STANDARD", "PRO", "CAMPUS", "COMMUNITY");
        // v2 (V42): FREE, BASIC, PRO y CAMPUS se ofrecen; STANDARD y COMMUNITY quedan ocultos pero vigentes para quien los tiene.
        assertThat(jdbc.sql("SELECT count(*) FROM billing_plan WHERE active").query(Integer.class).single()).isEqualTo(4);
        assertThat(jdbc.sql("SELECT code FROM billing_plan WHERE active ORDER BY sort_order").query(String.class).list()).containsExactly("FREE", "BASIC", "PRO", "CAMPUS");
        assertThat(jdbc.sql("SELECT max_users FROM billing_plan WHERE code = 'FREE'").query(Integer.class).single()).isEqualTo(30);
        assertThat(jdbc.sql("SELECT ai_calls_month FROM billing_plan WHERE code = 'FREE'").query(Integer.class).single()).isEqualTo(100);
        assertThat(jdbc.sql("SELECT monthly_price_cents FROM billing_plan WHERE code = 'CAMPUS'").query(Integer.class).single()).isEqualTo(16900);
        assertThat(jdbc.sql("SELECT count(*) FROM billing_addon_pack WHERE active").query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT id FROM billing_plan WHERE code = 'FREE'").query(UUID.class).single())
                .isEqualTo(UUID.fromString("00000000-0000-0000-0000-00000000b001"));
        assertThat(jdbc.sql("SELECT monthly_price_cents FROM billing_plan WHERE code = 'COMMUNITY'").query(Integer.class).single()).isEqualTo(2000);
    }

    @Test
    void newTenantAdminHasBillingManageCapability() {
        TestFixtures.ProvisionedTenant t = provision("bsch");
        // role_capability tiene RLS forzada: una sola conexión (dueño) con app.tenant_id fijado, como V18MigrationTest.
        Integer n;
        try (SingleConnectionDataSource ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true)) {
            JdbcTemplate j = new JdbcTemplate(ds);
            j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, t.tenantId().toString());
            n = j.queryForObject("""
                    SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                    WHERE r.tenant_id = ? AND r.code = 'admin' AND rc.capability_code = 'billing:manage'""",
                    Integer.class, t.tenantId());
        }
        assertThat(n).isEqualTo(1);
    }

    @Test
    void billingSettingsValidateRanges() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        try {
            settings.update(root, Map.of(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "20", SettingKeys.PAYPAL_MODE, "sandbox"));
            assertThat(settings.fresh().values()).containsEntry(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "20");
            assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "95")).isInstanceOf(DomainException.class);
            assertThatThrownBy(() -> settings.validate(SettingKeys.PAYPAL_MODE, "test")).isInstanceOf(DomainException.class);
            assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_SALES_CONTACT_URL, "http://x")).isInstanceOf(DomainException.class);
            settings.validate(SettingKeys.BILLING_SALES_CONTACT_URL, "mailto:ventas@aulasvirtuales.cloud");
        } finally {
            settings.clear(root, SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT);
            settings.clear(root, SettingKeys.PAYPAL_MODE);
        }
    }

    @Test
    void deletingTenantCascadesSubscriptionsAndPayments() {
        TestFixtures.ProvisionedTenant t = provision("bcas");
        UUID plan = plans.byCode("BASIC").orElseThrow().id();
        Instant now = Instant.now();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        subs.insert(new SubscriptionStore.Sub(first, t.tenantId(), plan, SubscriptionPeriod.MONTHLY, SubscriptionSource.MANUAL,
                SubscriptionStatus.EXPIRED, null, now.minus(Duration.ofDays(40)), now.minus(Duration.ofDays(40)), now.minus(Duration.ofDays(10)),
                false, null, null, null, null, null, now, now));
        subs.insert(new SubscriptionStore.Sub(second, t.tenantId(), plan, SubscriptionPeriod.MONTHLY, SubscriptionSource.MANUAL,
                SubscriptionStatus.ACTIVE, null, now.minus(Duration.ofDays(10)), now.minus(Duration.ofDays(10)), now.plus(Duration.ofDays(20)),
                false, null, first, null, null, null, now, now));
        superuser("""
                INSERT INTO billing_payment (id, tenant_id, subscription_id, kind, amount_cents, status, paid_at)
                VALUES (gen_random_uuid(), '%s', '%s', 'PLATFORM_PLAN', 1000, 'COMPLETED', now())""".formatted(t.tenantId(), second));
        assertThat(superuserCount("SELECT count(*) FROM tenant_subscription WHERE tenant_id = ?", t.tenantId())).isEqualTo(2);
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = ?", t.tenantId())).isEqualTo(1);

        superuser("DELETE FROM tenant WHERE id = '" + t.tenantId() + "'");

        assertThat(superuserCount("SELECT count(*) FROM tenant WHERE id = ?", t.tenantId())).isZero();
        assertThat(superuserCount("SELECT count(*) FROM tenant_subscription WHERE tenant_id = ?", t.tenantId())).isZero();
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = ?", t.tenantId())).isZero();
    }

    @Test
    void paymentChargesAreNullableAndNonNegative() {
        TestFixtures.ProvisionedTenant t = provision("bchg");
        String insert = "INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at%s) VALUES (gen_random_uuid(), '" + t.tenantId()
                + "', 'PLATFORM_PLAN', 1000, 'COMPLETED', now()%s)";
        superuser(insert.formatted("", ""));   // sin cargos: todo NULL
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = ? AND fee_cents IS NULL AND fee_estimated IS NULL AND commission_pct IS NULL AND commission_cents IS NULL", t.tenantId())).isEqualTo(1);
        superuser(insert.formatted(", fee_cents, fee_estimated, commission_pct, commission_cents", ", 84, true, 8.00, 80"));
        String[][] bads = {{", -1, true, 8.00, 80", "fee_cents_check"}, {", 84, true, -1, 80", "commission_pct_check"}, {", 84, true, 8.00, -1", "commission_cents_check"}};
        for (String[] bad : bads) {
            assertThatThrownBy(() -> superuser(insert.formatted(", fee_cents, fee_estimated, commission_pct, commission_cents", bad[0])))
                    .hasStackTraceContaining(bad[1]);
        }
    }
}
