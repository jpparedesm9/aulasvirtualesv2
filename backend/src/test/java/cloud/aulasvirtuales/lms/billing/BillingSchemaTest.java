package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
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

    @Test
    void seedsFivePlansWithFixedIdsAndOnlyFourActive() {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        List<String> codes = jdbc.sql("SELECT code FROM billing_plan ORDER BY sort_order").query(String.class).list();
        assertThat(codes).containsExactly("FREE", "BASIC", "STANDARD", "PRO", "COMMUNITY");
        assertThat(jdbc.sql("SELECT count(*) FROM billing_plan WHERE active").query(Integer.class).single()).isEqualTo(4);
        assertThat(jdbc.sql("SELECT id FROM billing_plan WHERE code = 'FREE'").query(UUID.class).single())
                .isEqualTo(UUID.fromString("00000000-0000-0000-0000-00000000b001"));
        assertThat(jdbc.sql("SELECT monthly_price_cents FROM billing_plan WHERE code = 'COMMUNITY'").query(Integer.class).single()).isEqualTo(2000);
    }

    @Test
    void newTenantAdminHasBillingManageCapability() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("bsch");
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
        settings.update(root, Map.of(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "20", SettingKeys.PAYPAL_MODE, "sandbox"));
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "20");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "95")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate(SettingKeys.PAYPAL_MODE, "test")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_SALES_CONTACT_URL, "http://x")).isInstanceOf(DomainException.class);
        settings.validate(SettingKeys.BILLING_SALES_CONTACT_URL, "mailto:ventas@aulasvirtuales.cloud");
        settings.clear(root, SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT);
        settings.clear(root, SettingKeys.PAYPAL_MODE);
    }
}
