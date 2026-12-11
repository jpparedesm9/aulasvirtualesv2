package cloud.aulasvirtuales.lms.auth.internal.sso;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoFlow;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoPass;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoFlowRepository;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoPassRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SsoStoresTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired SsoFlowRepository flows;
    @Autowired SsoPassRepository passes;
    @Autowired TenantSignInStore store;

    @Test
    void flowIsConsumedOnce() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("sso-f");
        String hash = UUID.randomUUID().toString();
        flows.saveAndFlush(new SsoFlow(hash, t.tenantId(), "google", "nonce", "verifier", "aula.example.test", "/cursos", "bind",
                Instant.now().plusSeconds(600), "web"));

        var first = flows.consumeByStateHash(hash);
        assertThat(first).isPresent();
        assertThat(first.get().getNonce()).isEqualTo("nonce");
        assertThat(first.get().getCodeVerifier()).isEqualTo("verifier");
        assertThat(first.get().getNextPath()).isEqualTo("/cursos");
        assertThat(flows.consumeByStateHash(hash)).isEmpty();
    }

    @Test
    void passCannotBeUsedTwiceNorAfterExpiry() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("sso-p");
        TestFixtures.ProvisionedTenant other = fixtures.provision("sso-p2");
        Instant now = Instant.now();
        String hash = UUID.randomUUID().toString();
        passes.saveAndFlush(new SsoPass(hash, t.tenantId(), t.adminUserId(), "bind", now.plusSeconds(60)));

        assertThat(passes.consume(hash, other.tenantId(), now)).isEmpty();            // another institution
        assertThat(passes.consume(hash, t.tenantId(), now.plusSeconds(61))).isEmpty(); // expired
        var used = passes.consume(hash, t.tenantId(), now);
        assertThat(used).isPresent();
        assertThat(used.get().getUserId()).isEqualTo(t.adminUserId());
        assertThat(passes.consume(hash, t.tenantId(), now)).isEmpty();                 // already used
    }

    @Test
    void signInConfigRoundTrip() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("sso-c");
        TestFixtures.ProvisionedTenant other = fixtures.provision("sso-c2");
        TenantSignInConfig saved = new TenantSignInConfig("google", true, 1, TenantSignInConfig.Signup.DOMAINS, List.of("colegio.edu.ec"));

        TenantContext.runAs(t.tenantId(), () -> {
            assertThat(store.find("google")).isEmpty();                                // no row = disabled
            store.save(saved);
            assertThat(store.find("google")).contains(saved);
            assertThat(store.list()).containsExactly(saved);
            store.save(new TenantSignInConfig("google", false, 1, TenantSignInConfig.Signup.NONE, List.of()));
            assertThat(store.find("google")).get().extracting(TenantSignInConfig::enabled, TenantSignInConfig::signup)
                    .containsExactly(false, TenantSignInConfig.Signup.NONE);
        });
        TenantContext.runAs(other.tenantId(), () -> {
            assertThat(store.find("google")).isEmpty();
            assertThat(store.list()).isEmpty();
        });
    }
}
