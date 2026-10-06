package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

class UserAccountServiceTest extends AbstractIntegrationTest {

    @Autowired UserAccounts accounts;
    @Autowired AppUserRepository repo;
    @Autowired TenantRepository tenants;
    @Autowired TransactionTemplate tx;

    UUID tenantId;

    @BeforeEach
    void seedTenant() {
        tenantId = tx.execute(s -> {
            Tenant t = new Tenant("idn-" + System.nanoTime() % 1_000_000, "Idn", "es");
            t.setSettings(Map.of("lockout", Map.of("threshold", 3, "windowMinutes", 30, "durationMinutes", 15),
                                 "password", Map.of("minLength", 10, "requireUpper", true)));
            return tenants.save(t).getId();
        });
        TenantContext.set(tenantId);
    }

    @AfterEach
    void clear() { TenantContext.clear(); }

    @Test
    void createsUserWithArgon2HashAndVerifies() {
        UserAccount u = accounts.create(new NewUser("laura", "Laura@Idn.test", "Laura", "ClaveLarga123", "es"));
        assertThat(accounts.verifyPassword(u.id(), "ClaveLarga123")).isTrue();
        assertThat(accounts.verifyPassword(u.id(), "otra")).isFalse();
        assertThat(repo.findById(u.id()).orElseThrow().getPasswordHash()).startsWith("{argon2}");
        assertThat(accounts.findByLogin("laura@idn.test")).isPresent();
        assertThat(accounts.findByLogin("laura")).isPresent();
    }

    @Test
    void enforcesTenantPasswordPolicy() {
        assertThatThrownBy(() -> accounts.create(new NewUser("pepe", "pepe@idn.test", "Pepe", "corta1", "es")))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PASSWORD_POLICY);
    }

    @Test
    void locksAfterThresholdAndResetsOnSuccess() {
        UserAccount u = accounts.create(new NewUser("mario", "mario@idn.test", "Mario", "ClaveLarga123", "es"));
        accounts.recordFailure(u.id());
        accounts.recordFailure(u.id());
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isFalse();
        accounts.recordFailure(u.id());
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isTrue();
        accounts.recordSuccess(u.id());
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isFalse();
    }

    @Test
    void legacyBcryptHashIsAcceptedAndUpgraded() {
        UserAccount u = accounts.create(new NewUser("vera", "vera@idn.test", "Vera", "ClaveLarga123", "es"));
        tx.executeWithoutResult(s -> repo.findById(u.id()).orElseThrow()
                .setPasswordHash("{bcrypt}" + new BCryptPasswordEncoder().encode("ViejaClave123")));
        assertThat(accounts.verifyPassword(u.id(), "ViejaClave123")).isTrue();
        assertThat(repo.findById(u.id()).orElseThrow().getPasswordHash()).startsWith("{argon2}");
    }
}
