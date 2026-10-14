package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

/**
 * Configuración de test por defecto ({@code app.billing.enforce-plan=false}): el plan no limita, pero sigue siendo el real.
 * No extiende {@link BillingTestSupport} (que fuerza {@code enforce-plan=true}), así que limpia su propia institución.
 */
class EntitlementServiceNotEnforcedTest extends AbstractIntegrationTest {

    @Autowired Entitlements entitlements;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;

    private final List<UUID> tenants = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        try (Connection c = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); Statement st = c.createStatement()) {
            for (UUID id : tenants) st.execute("DELETE FROM tenant WHERE id = '" + id + "'");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        tenants.clear();
    }

    @Test
    void freeTenantIsNotLimitedWhenEnforcementIsOff() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("entoff");
        tenants.add(t.tenantId());
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("FREE");
        assertThat(e.kind()).isEqualTo(PlanKind.FREE);
        assertThat(e.maxUsers()).isNull();
        assertThat(e.usedUsers()).isEqualTo(1);
        assertThat(e.aiEnabled()).isTrue();
        assertThat(e.sellingEnabled()).isTrue();
    }
}
