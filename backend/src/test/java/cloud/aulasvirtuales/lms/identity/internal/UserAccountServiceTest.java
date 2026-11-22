package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.PreparedPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class UserAccountServiceTest extends AbstractIntegrationTest {

    @Autowired UserAccounts accounts;
    @Autowired AppUserRepository repo;
    @Autowired TenantRepository tenants;
    @Autowired TransactionTemplate tx;
    @Autowired PlatformTransactionManager txManager;
    @Autowired PasswordPolicy policy;
    @Autowired SecurityPolicies policies;
    @Autowired LoginAttemptService attempts;
    @Autowired ObjectProvider<UserSlotGuard> slotGuard;
    @Autowired Messages messages;
    @Autowired ApplicationEventPublisher events;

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

    @Test
    void recordFailureSurvivesRollbackOfCaller() {
        UserAccount u = accounts.create(new NewUser("rita", "rita@idn.test", "Rita", "ClaveLarga123", "es"));
        tx.execute(status -> {
            accounts.recordFailure(u.id());
            status.setRollbackOnly();
            return null;
        });
        int count = tx.execute(s -> repo.findById(u.id()).orElseThrow().getFailedLoginCount());
        assertThat(count).isEqualTo(1);
    }

    @Test
    void concurrentFailuresAreNotLost() throws Exception {
        UUID otherTenant = tx.execute(s -> {
            Tenant t = new Tenant("conc-" + System.nanoTime() % 1_000_000, "Conc", "es");
            t.setSettings(Map.of("lockout", Map.of("threshold", 10, "windowMinutes", 30, "durationMinutes", 15)));
            return tenants.save(t).getId();
        });
        TenantContext.set(otherTenant);
        UserAccount u = accounts.create(new NewUser("conc", "conc@idn.test", "Conc", "ClaveLarga123", "es"));

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    TenantContext.set(otherTenant);
                    try {
                        start.await();
                        accounts.recordFailure(u.id());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        TenantContext.clear();
                    }
                }));
            }
            start.countDown();
            for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isTrue();
        int count = tx.execute(s -> repo.findById(u.id()).orElseThrow().getFailedLoginCount());
        assertThat(count).isEqualTo(threads);
    }

    @Test
    void createRejectsAUsernameOutsideTheAccountFormat() {
        for (String bad : List.of("ab", "has space", "x".repeat(65))) {
            assertThatThrownBy(() -> accounts.create(new NewUser(bad, "fmt@idn.test", "Fmt", "ClaveLarga123", "es")))
                    .isInstanceOf(DomainException.class)
                    .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
        }
    }

    @Test
    void createRejectsAMalformedEmail() {
        assertThatThrownBy(() -> accounts.create(new NewUser("fmtuser", "not-an-email", "Fmt", "ClaveLarga123", "es")))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }

    @Test
    void duplicateEmailIsConflict() {
        accounts.create(new NewUser("dup1", "dup@idn.test", "Dup", "ClaveLarga123", "es"));
        assertThatThrownBy(() -> accounts.create(new NewUser("dup2", "DUP@idn.test", "Dup", "ClaveLarga123", "es")))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void duplicateUsernameIgnoringCaseIsConflict() {
        accounts.create(new NewUser("dupuser", "a@idn.test", "A", "ClaveLarga123", "es"));
        assertThatThrownBy(() -> accounts.create(new NewUser("DupUser", "b@idn.test", "B", "ClaveLarga123", "es")))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void changePasswordEnforcesPolicyThenNewPasswordVerifies() {
        UserAccount u = accounts.create(new NewUser("cambio", "cambio@idn.test", "Cambio", "ClaveLarga123", "es"));
        assertThatThrownBy(() -> accounts.changePassword(u.id(), accounts.preparePassword("corta")))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PASSWORD_POLICY);
        assertThat(accounts.verifyPassword(u.id(), "ClaveLarga123")).isTrue();

        accounts.changePassword(u.id(), accounts.preparePassword("NuevaClave456"));
        assertThat(accounts.verifyPassword(u.id(), "NuevaClave456")).isTrue();
        assertThat(accounts.verifyPassword(u.id(), "ClaveLarga123")).isFalse();
    }

    @Test
    void findByLoginIsCaseInsensitiveOnUsername() {
        accounts.create(new NewUser("Laura", "laura2@idn.test", "Laura", "ClaveLarga123", "es"));
        assertThat(accounts.findByLogin("LAURA")).isPresent();
        assertThat(accounts.findByLogin("LAURA2@IDN.TEST")).isPresent();
    }

    /**
     * El hash es caro a propósito (Argon2, 16 MiB): se calcula sin transacción abierta para no retener una conexión del pool mientras
     * dura. Se arma el servicio a mano con un hasher que mira si hay transacción y se le ponen las mismas anotaciones que le pone Spring
     * (un contexto propio con el bean sustituido agota las conexiones de la suite).
     */
    @Test
    void thePasswordIsVerifiedWithNoTransactionOpen() {
        UserAccount u = accounts.create(new NewUser("txuser", "tx@idn.test", "Tx", "ClaveLarga123", "es"));
        List<Boolean> inTransaction = new ArrayList<>();
        PasswordHasher probe = new PasswordHasher() {
            @Override
            public boolean matches(String raw, String hash) {
                inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
                return super.matches(raw, hash);
            }
        };
        UserAccounts proxied = transactional(new UserAccountService(repo, probe, policy, policies, attempts, slotGuard, messages, events));

        assertThat(proxied.verifyPassword(u.id(), "ClaveLarga123")).isTrue();
        assertThat(proxied.verifyPassword(u.id(), "otra")).isFalse();
        assertThat(inTransaction).containsExactly(false, false);
    }

    // ---- contraseña preparada: la política y el hash, antes de la transacción que la guarda

    @Test
    void anAccountCreatedWithAPreparedPasswordVerifiesWithIt() {
        UserAccount active = accounts.create(new NewUser("prep", "prep@idn.test", "Prep", null, "es"), accounts.preparePassword("ClaveLarga123"));
        assertThat(active.status()).isEqualTo(UserAccount.UserStatusView.ACTIVE);
        assertThat(accounts.verifyPassword(active.id(), "ClaveLarga123")).isTrue();

        UserAccount pending = accounts.createPending(new NewUser("pend", "pend@idn.test", "Pend", null, "es"), accounts.preparePassword("ClaveLarga456"));
        assertThat(pending.status()).isEqualTo(UserAccount.UserStatusView.PENDING);
        assertThat(accounts.verifyPassword(pending.id(), "ClaveLarga456")).isTrue();
    }

    @Test
    void preparingAPasswordEnforcesThePolicy() {
        assertThatThrownBy(() -> accounts.preparePassword("corta")).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PASSWORD_POLICY);
    }

    /** Solo vale lo que devuelve {@code preparePassword}: nadie fija un hash a su gusto pasando su propia implementación. */
    @Test
    void aPreparedPasswordFromSomewhereElseIsRefused() {
        UserAccount u = accounts.create(new NewUser("ajena", "ajena@idn.test", "Ajena", "ClaveLarga123", "es"));
        assertThatThrownBy(() -> accounts.changePassword(u.id(), new PreparedPassword() { })).isInstanceOf(IllegalArgumentException.class);
        assertThat(accounts.verifyPassword(u.id(), "ClaveLarga123")).isTrue();
    }

    /** Mismas anotaciones que le pone Spring (ver {@link #thePasswordIsVerifiedWithNoTransactionOpen}): preparar no abre transacción. */
    @Test
    void aPasswordIsPreparedWithNoTransactionOpen() {
        List<Boolean> inTransaction = new ArrayList<>();
        PasswordHasher probe = new PasswordHasher() {
            @Override
            public String hash(String raw) {
                inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
                return super.hash(raw);
            }
        };
        UserAccounts proxied = transactional(new UserAccountService(repo, probe, policy, policies, attempts, slotGuard, messages, events));

        UserAccount u = proxied.create(new NewUser("sintx", "sintx@idn.test", "Sin Tx", null, "es"), proxied.preparePassword("ClaveLarga123"));
        proxied.changePassword(u.id(), proxied.preparePassword("NuevaClave456"));

        assertThat(inTransaction).containsExactly(false, false);
        assertThat(accounts.verifyPassword(u.id(), "NuevaClave456")).isTrue();
    }

    private UserAccounts transactional(UserAccountService target) {
        ProxyFactory factory = new ProxyFactory(target);
        factory.addAdvice(new TransactionInterceptor(txManager, new AnnotationTransactionAttributeSource()));
        return (UserAccounts) factory.getProxy();
    }
}
