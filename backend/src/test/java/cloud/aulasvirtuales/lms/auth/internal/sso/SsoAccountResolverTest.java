package cloud.aulasvirtuales.lms.auth.internal.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.ExternalIdentity;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.SsoFailure;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.VerifiedIdentity;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.ExternalIdentityRepository;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccount.UserStatusView;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UserCreated;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@RecordApplicationEvents
class SsoAccountResolverTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired SsoAccountResolver resolver;
    @MockitoSpyBean UserAccounts accounts;
    @MockitoSpyBean ExternalIdentityRepository links;
    @Autowired ApplicationEvents events;
    @MockitoBean UserSlotGuard slots;

    private static final TenantSignInConfig ANYONE = new TenantSignInConfig("google", true, 1, Signup.ANYONE, List.of());
    private static final TenantSignInConfig NONE = new TenantSignInConfig("google", true, 1, Signup.NONE, List.of());
    private static final TenantSignInConfig DOMAINS = new TenantSignInConfig("google", true, 1, Signup.DOMAINS,
            List.of("colegio.edu.ec", "alumnos.colegio.edu.ec"));

    private static VerifiedIdentity google(String subject, String email, String hd) {
        return new VerifiedIdentity("google", subject, email.toLowerCase(), hd != null, hd, "Persona " + subject);
    }

    private <T> T in(TestFixtures.ProvisionedTenant t, Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    private UserAccount register(TestFixtures.ProvisionedTenant t, String email) {
        return in(t, () -> accounts.create(new NewUser(email.split("@")[0].toLowerCase(), email, "Registrada", "ClaveSegura123", "es")));
    }

    private void expectFailure(TestFixtures.ProvisionedTenant t, VerifiedIdentity id, TenantSignInConfig cfg, String code) {
        assertThatThrownBy(() -> resolver.resolve(t.tenantId(), id, cfg)).isInstanceOf(SsoFailure.class)
                .extracting(e -> ((SsoFailure) e).code()).isEqualTo(code);
    }

    private List<ExternalIdentity> linksOf(TestFixtures.ProvisionedTenant t, UUID userId) {
        return in(t, () -> links.findByUserId(userId));
    }

    @Test
    void linksExistingAccountByEmailIgnoringCase() {
        var t = fixtures.provision("sso-r1");
        UserAccount maria = register(t, "maria@colegio.edu.ec");

        UUID id = resolver.resolve(t.tenantId(), google("g-1", "Maria@Colegio.edu.ec", null), ANYONE);

        assertThat(id).isEqualTo(maria.id());
        List<ExternalIdentity> l = linksOf(t, maria.id());
        assertThat(l).hasSize(1);
        assertThat(l.get(0).getSubject()).isEqualTo("g-1");
        assertThat(l.get(0).getLastUsedAt()).isNotNull();
        // resolver no es entrar: el último ingreso lo anota el canje del pase (SsoFlowTest)
        assertThat(in(t, () -> accounts.findById(maria.id()).orElseThrow().lastLoginAt())).isNull();
        // segundo ingreso: por el vínculo
        assertThat(resolver.resolve(t.tenantId(), google("g-1", "maria@colegio.edu.ec", null), ANYONE)).isEqualTo(maria.id());
        assertThat(linksOf(t, maria.id())).hasSize(1);
    }

    @Test
    void knownSubjectWinsOverEmailChange() {
        var t = fixtures.provision("sso-r2");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        resolver.resolve(t.tenantId(), google("g-2", "maria@colegio.edu.ec", null), ANYONE);

        UUID id = resolver.resolve(t.tenantId(), google("g-2", "maria.nueva@otro.org", null), ANYONE);

        assertThat(id).isEqualTo(maria.id());
        assertThat(in(t, () -> accounts.findByLogin("maria.nueva@otro.org"))).isEmpty();
    }

    @Test
    void refusesSecondSubjectForSameAccountAndProvider() {
        var t = fixtures.provision("sso-r3");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        resolver.resolve(t.tenantId(), google("g-3a", "maria@colegio.edu.ec", null), ANYONE);

        expectFailure(t, google("g-3b", "maria@colegio.edu.ec", null), ANYONE, "linked_elsewhere");

        assertThat(linksOf(t, maria.id())).extracting(ExternalIdentity::getSubject).containsExactly("g-3a");
    }

    @Test
    void uniqueConstraintsRejectDuplicateLinks() {
        var t = fixtures.provision("sso-r3b");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        UserAccount juan = register(t, "juan@colegio.edu.ec");
        in(t, () -> links.saveAndFlush(new ExternalIdentity(maria.id(), "google", "g-u", "maria@colegio.edu.ec")));

        assertThatThrownBy(() -> in(t, () -> links.saveAndFlush(new ExternalIdentity(juan.id(), "google", "g-u", "juan@colegio.edu.ec"))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);       // (proveedor, identificador)
        assertThatThrownBy(() -> in(t, () -> links.saveAndFlush(new ExternalIdentity(maria.id(), "google", "g-v", "maria@colegio.edu.ec"))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);       // (cuenta, proveedor)
        assertThat(in(t, () -> links.findByProviderAndSubject("google", "g-u"))).get().extracting(ExternalIdentity::getUserId).isEqualTo(maria.id());
        assertThat(in(t, () -> links.findByUserIdAndProvider(juan.id(), "google"))).isEmpty();
    }

    @Test
    void anyoneCreatesAccountWithoutPasswordAndNoWelcome() {
        var t = fixtures.provision("sso-r4");

        UUID id = resolver.resolve(t.tenantId(), google("g-4", "Persona.Nueva@gmail.com", null), ANYONE);

        UserAccount created = in(t, () -> accounts.findById(id).orElseThrow());
        assertThat(created.status()).isEqualTo(UserStatusView.ACTIVE);
        assertThat(created.hasPassword()).isFalse();
        assertThat(created.email()).isEqualTo("persona.nueva@gmail.com");
        assertThat(created.displayName()).isEqualTo("Persona g-4");
        assertThat(created.username()).matches("persona\\.nueva-[0-9a-f]{6}");
        assertThat(created.lastLoginAt()).isNull();   // lo anota el canje del pase
        assertThat(linksOf(t, id)).hasSize(1);
        assertThat(events.stream(UserCreated.class).count()).isZero();
    }

    @Test
    void createdAccountFallsBackToEmailLocalPartWhenProviderGivesNoName() {
        var t = fixtures.provision("sso-r4b");
        VerifiedIdentity noName = new VerifiedIdentity("google", "g-4b", "sin.nombre@gmail.com", false, null, null);

        UUID id = resolver.resolve(t.tenantId(), noName, ANYONE);

        assertThat(in(t, () -> accounts.findById(id).orElseThrow().displayName())).isEqualTo("sin.nombre");
    }

    @Test
    void domainsRejectsPersonalAccountWithDomainEmail() {
        var t = fixtures.provision("sso-r5");

        expectFailure(t, google("g-5", "ana@colegio.edu.ec", null), DOMAINS, "domain_not_allowed");
        expectFailure(t, google("g-5b", "ana@colegio.edu.ec", "otro.org"), DOMAINS, "domain_not_allowed");
        assertThat(in(t, () -> accounts.findByLogin("ana@colegio.edu.ec"))).isEmpty();
    }

    @Test
    void domainsAcceptsSecondaryDomainWithPrimaryHd() {
        var t = fixtures.provision("sso-r6");

        UUID id = resolver.resolve(t.tenantId(), google("g-6", "ana@alumnos.colegio.edu.ec", "colegio.edu.ec"), DOMAINS);

        assertThat(in(t, () -> accounts.findById(id).orElseThrow().email())).isEqualTo("ana@alumnos.colegio.edu.ec");
    }

    @Test
    void domainsAcceptsManagedMicrosoftAccountOfDeclaredDomain() {
        var t = fixtures.provision("sso-r6b");
        TenantSignInConfig cfg = new TenantSignInConfig("microsoft", true, 2, Signup.DOMAINS, List.of("colegio.edu.ec"));
        VerifiedIdentity org = new VerifiedIdentity("microsoft", "tid:oid", "ana@colegio.edu.ec", true, null, "Ana");
        VerifiedIdentity personal = new VerifiedIdentity("microsoft", "tid2:oid2", "bob@colegio.edu.ec", false, null, "Bob");

        assertThat(resolver.resolve(t.tenantId(), org, cfg)).isNotNull();
        expectFailure(t, personal, cfg, "domain_not_allowed");
    }

    @Test
    void domainsRejectsExistingAccountOfOtherDomain() {
        var t = fixtures.provision("sso-r7");
        UserAccount luis = register(t, "luis@gmail.com");

        expectFailure(t, google("g-7", "luis@gmail.com", null), DOMAINS, "domain_not_allowed");

        assertThat(linksOf(t, luis.id())).isEmpty();
    }

    @Test
    void noneRejectsUnknown() {
        var t = fixtures.provision("sso-r8");

        expectFailure(t, google("g-8", "nadie@gmail.com", null), NONE, "not_registered");

        assertThat(in(t, () -> accounts.findByLogin("nadie@gmail.com"))).isEmpty();
    }

    @Test
    void noneStillLetsRegisteredAccountsIn() {
        var t = fixtures.provision("sso-r8b");
        UserAccount maria = register(t, "maria@colegio.edu.ec");

        assertThat(resolver.resolve(t.tenantId(), google("g-8b", "maria@colegio.edu.ec", null), NONE)).isEqualTo(maria.id());
    }

    @Test
    void noSeats() {
        var t = fixtures.provision("sso-r9");
        doThrow(new DomainException(ErrorCode.PLAN_LIMIT_REACHED)).when(slots).requireSlot();

        expectFailure(t, google("g-9", "lleno@gmail.com", null), ANYONE, "no_seats");

        assertThat(in(t, () -> accounts.findByLogin("lleno@gmail.com"))).isEmpty();
        assertThat(links.findAll()).noneMatch(l -> "g-9".equals(l.getSubject()));
    }

    @Test
    void suspended() {
        var t = fixtures.provision("sso-r10");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        in(t, () -> accounts.update(maria.id(), null, null, null, UserStatusView.SUSPENDED, null));

        expectFailure(t, google("g-10", "maria@colegio.edu.ec", null), ANYONE, "suspended");
        assertThat(linksOf(t, maria.id())).isEmpty();
    }

    @Test
    void suspendedAfterLinkingStillRefused() {
        var t = fixtures.provision("sso-r10b");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        resolver.resolve(t.tenantId(), google("g-10b", "maria@colegio.edu.ec", null), ANYONE);
        in(t, () -> accounts.update(maria.id(), null, null, null, UserStatusView.SUSPENDED, null));

        expectFailure(t, google("g-10b", "maria@colegio.edu.ec", null), ANYONE, "suspended");
    }

    @Test
    void pendingIsNotLinked() {
        var t = fixtures.provision("sso-r11");
        UserAccount pending = in(t, () -> accounts.createPending(new NewUser("pendiente", "pendiente@colegio.edu.ec", "Pendiente", "ClaveSegura123", "es")));

        expectFailure(t, google("g-11", "pendiente@colegio.edu.ec", null), ANYONE, "pending");

        assertThat(linksOf(t, pending.id())).isEmpty();
        assertThat(in(t, () -> accounts.findById(pending.id()).orElseThrow().status())).isEqualTo(UserStatusView.PENDING);
    }

    @Test
    void doesNotClearPasswordLockout() {
        var t = fixtures.provision("sso-r12");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        for (int i = 0; i < 30; i++) in(t, () -> { accounts.recordFailure(maria.id()); return null; });
        assertThat(in(t, () -> accounts.findById(maria.id()).orElseThrow().locked())).isTrue();

        resolver.resolve(t.tenantId(), google("g-12", "maria@colegio.edu.ec", null), ANYONE);

        UserAccount after = in(t, () -> accounts.findById(maria.id()).orElseThrow());
        assertThat(after.locked()).isTrue();
        assertThat(after.lastLoginAt()).isNull();   // lo anota el canje del pase; tampoco allí se borra el bloqueo
    }

    @Test
    void sameSubjectRaceIsRetryableNotLinkedElsewhere() {
        var t = fixtures.provision("sso-r13");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        in(t, () -> links.saveAndFlush(new ExternalIdentity(maria.id(), "google", "g-13", "maria@colegio.edu.ec")));
        // la lectura previa no ve el vínculo que otro ingreso de la misma persona acaba de crear
        doReturn(java.util.Optional.empty()).when(links).findByProviderAndSubject("google", "g-13");
        doReturn(java.util.Optional.empty()).when(links).findByUserIdAndProvider(maria.id(), "google");

        expectFailure(t, google("g-13", "maria@colegio.edu.ec", null), ANYONE, "failed");
    }

    @Test
    void otherSubjectRaceForSameAccountIsLinkedElsewhere() {
        var t = fixtures.provision("sso-r14");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        in(t, () -> links.saveAndFlush(new ExternalIdentity(maria.id(), "google", "g-14a", "maria@colegio.edu.ec")));
        doReturn(java.util.Optional.empty()).when(links).findByUserIdAndProvider(maria.id(), "google");

        expectFailure(t, google("g-14b", "maria@colegio.edu.ec", null), ANYONE, "linked_elsewhere");
        assertThat(in(t, () -> links.findByUserId(maria.id()))).extracting(ExternalIdentity::getSubject).containsExactly("g-14a");
    }

    @Test
    void linkConflictWhileCreatingRollsBackTheNewAccount() {
        var t = fixtures.provision("sso-r15");
        UserAccount juan = register(t, "juan@colegio.edu.ec");
        in(t, () -> links.saveAndFlush(new ExternalIdentity(juan.id(), "google", "g-15", "juan@colegio.edu.ec")));
        doReturn(java.util.Optional.empty()).when(links).findByProviderAndSubject("google", "g-15");

        expectFailure(t, google("g-15", "nueva@gmail.com", null), ANYONE, "failed");

        assertThat(in(t, () -> accounts.findByEmail("nueva@gmail.com"))).isEmpty();      // la cuenta recién creada se deshizo
        assertThat(in(t, () -> links.findByUserId(juan.id()))).hasSize(1);
    }

    @Test
    void accountCreatedConcurrentlyByEmailIsFailedAndLeavesNoLink() {
        var t = fixtures.provision("sso-r16");
        UserAccount ana = register(t, "ana@gmail.com");
        doReturn(java.util.Optional.empty()).when(accounts).findByEmail("ana@gmail.com");

        expectFailure(t, google("g-16", "ana@gmail.com", null), ANYONE, "failed");

        assertThat(in(t, () -> links.findByUserId(ana.id()))).isEmpty();
    }

    @Test
    void sameEmailAndSubjectInTwoTenantsStayIsolated() {
        var a = fixtures.provision("sso-r17a");
        var b = fixtures.provision("sso-r17b");
        UserAccount inA = register(a, "maria@colegio.edu.ec");
        UserAccount inB = register(b, "maria@colegio.edu.ec");
        VerifiedIdentity same = google("g-17", "maria@colegio.edu.ec", null);

        assertThat(resolver.resolve(a.tenantId(), same, ANYONE)).isEqualTo(inA.id());
        assertThat(in(b, () -> links.findByProviderAndSubject("google", "g-17"))).isEmpty();   // B no ve el vínculo de A
        assertThat(linksOf(b, inB.id())).isEmpty();

        assertThat(resolver.resolve(b.tenantId(), same, ANYONE)).isEqualTo(inB.id());
        assertThat(in(a, () -> links.findByProviderAndSubject("google", "g-17"))).get().extracting(ExternalIdentity::getUserId).isEqualTo(inA.id());
        assertThat(in(b, () -> links.findByProviderAndSubject("google", "g-17"))).get().extracting(ExternalIdentity::getUserId).isEqualTo(inB.id());
        assertThat(linksOf(a, inA.id())).hasSize(1);
        assertThat(linksOf(b, inB.id())).hasSize(1);
    }

    @Test
    void linkedIdentityWhoseEmailLeftTheDeclaredDomainsIsRefused() {
        var t = fixtures.provision("sso-r18");
        UserAccount maria = register(t, "maria@colegio.edu.ec");
        resolver.resolve(t.tenantId(), google("g-18", "maria@colegio.edu.ec", "colegio.edu.ec"), DOMAINS);

        expectFailure(t, google("g-18", "maria@gmail.com", null), DOMAINS, "domain_not_allowed");
        assertThat(linksOf(t, maria.id())).hasSize(1);
    }
}
