package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

/**
 * Base de las pruebas de cobros: provisiona instituciones y cupones y los borra al terminar (el borrado de la institución arrastra
 * sus suscripciones y pagos en cascada) porque las tablas de cobros son globales y los barridos cuentan filas de toda la base.
 * No fuerza {@code app.billing.enforce-plan}: cada prueba que necesite el límite real lo declara con {@code @TestPropertySource}.
 */
public abstract class BillingTestSupport extends AbstractIntegrationTest {

    @Autowired protected TestFixtures fixtures;
    @Autowired protected DataSource dataSource;
    @Autowired protected Environment env;

    private final List<UUID> tenants = new ArrayList<>();
    private final List<UUID> coupons = new ArrayList<>();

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

    protected void superuser(String... statements) {
        try (Connection c = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); Statement st = c.createStatement()) {
            for (String sql : statements) st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
