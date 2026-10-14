package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** {@code /api/auth/me} se carga en cada página: un fallo del cálculo del plan no puede tumbarla (degrada a {@code entitlement: null}). */
@ExtendWith(OutputCaptureExtension.class)
class MeWithoutBillingTest extends AbstractIntegrationTest {

    /** Sustituye la puerta del derecho que ve el resto de módulos por una que siempre falla (los internos de cobros siguen con la real). */
    @TestConfiguration
    static class FailingEntitlements {
        @Bean @Primary
        Entitlements failingEntitlements() {
            return new Entitlements() {
                @Override public Entitlement current(UUID tenantId) { throw new IllegalStateException("billing down: secret detail"); }
                @Override public Entitlement current() { throw new IllegalStateException("billing down: secret detail"); }
                @Override public void requireAi() { throw new IllegalStateException("billing down: secret detail"); }
            };
        }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    @Test
    void meAnswersWithANullEntitlementWhenBillingFails(CapturedOutput output) {
        TestFixtures.ProvisionedTenant t = fixtures.provision("me-nobill");
        TenantApi api = new TenantApi(mvc, t.host());
        String token = api.login(t.adminEmail(), t.adminPassword());
        MvcTestResult me = api.get(token, "/api/auth/me");
        assertThat(me.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(me, "$.email")).isEqualTo(t.adminEmail());
        assertThat(TenantApi.<Object>json(me, "$.entitlement")).isNull();
        assertThat(output.getOut()).contains("IllegalStateException").doesNotContain("secret detail");
    }
}
