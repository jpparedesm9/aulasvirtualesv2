package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Configuración de test por defecto ({@code app.billing.enforce-plan=false}): el plan no limita, pero sigue siendo el real. */
class EntitlementServiceNotEnforcedTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired Entitlements entitlements;

    @Test
    void freeTenantIsNotLimitedWhenEnforcementIsOff() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("entoff");
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("FREE");
        assertThat(e.kind()).isEqualTo(PlanKind.FREE);
        assertThat(e.maxUsers()).isNull();
        assertThat(e.usedUsers()).isEqualTo(1);
        assertThat(e.aiEnabled()).isTrue();
        assertThat(e.sellingEnabled()).isTrue();
    }
}
