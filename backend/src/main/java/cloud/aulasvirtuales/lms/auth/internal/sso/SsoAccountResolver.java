package cloud.aulasvirtuales.lms.auth.internal.sso;

import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.ExternalIdentity;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.SsoFailure;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.VerifiedIdentity;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.ExternalIdentityRepository;
import cloud.aulasvirtuales.lms.identity.NewUserFromProvider;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccount.UserStatusView;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: SsoAccountResolver
 *
 * Decides which institution account signs in with a verified Google or Microsoft identity (spec §6–§7): an existing link,
 * an account by email (which gets linked), a new account according to «who can create an account», or a rejection with its
 * {@code sso_error} code. The password-attempt lockout is neither applied nor cleared on this path. It does not record {@code last_login_at}:
 * a return that is never redeemed for a session does not count as a sign-in.
 */
@Service
public class SsoAccountResolver {

    private final UserAccounts accounts;
    private final ExternalIdentityRepository links;
    private final TransactionTemplate tx;

    public SsoAccountResolver(UserAccounts accounts, ExternalIdentityRepository links, PlatformTransactionManager txManager) {
        this.accounts = accounts;
        this.links = links;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: resolve
     *
     * Runs the decision in a transaction with the given institution. Order: if the institution admits only declared domains and the
     * identity is not from one, it rejects; if there is already a link with that identity, that account signs in; otherwise it looks for
     * an account by email (and links it); if none exists, it creates an account unless the institution does not allow sign-ups. An
     * inactive account is rejected.
     *
     * Parameters:
     *
     *    tenantId - Institution of the flow.
     *    id       - Identity verified by the provider.
     *    cfg      - Sign-in configuration of the institution.
     *
     * Returns:
     *
     *    The id of the account that signs in.
     *
     * Throws:
     *
     *    SsoFailure with the appropriate notice if no account can sign in.
     */
    public UUID resolve(UUID tenantId, VerifiedIdentity id, TenantSignInConfig cfg) {
        return TenantContext.runAs(tenantId, () -> tx.execute(st -> resolveInTenant(id, cfg)));
    }

    private UUID resolveInTenant(VerifiedIdentity id, TenantSignInConfig cfg) {
        if (cfg.signup() == Signup.DOMAINS && !fromDeclaredDomain(id, cfg)) throw new SsoFailure("domain_not_allowed");

        ExternalIdentity link = links.findByProviderAndSubject(id.provider(), id.subject()).orElse(null);
        UUID userId;
        if (link != null) {
            UserAccount account = accounts.findById(link.getUserId()).orElseThrow(() -> SsoFailure.failed("linked account missing"));
            requireActive(account);
            userId = account.id();
        } else {
            Optional<UserAccount> byEmail = accounts.findByEmail(id.email());
            if (byEmail.isPresent()) {
                UserAccount account = byEmail.get();
                requireActive(account);
                if (links.findByUserIdAndProvider(account.id(), id.provider()).isPresent()) throw new SsoFailure("linked_elsewhere");
                link = link(account.id(), id);
                userId = account.id();
            } else {
                if (cfg.signup() == Signup.NONE) throw new SsoFailure("not_registered");
                userId = create(id).id();
                link = link(userId, id);
            }
        }
        link.markUsed(Instant.now());
        links.save(link);
        return userId;   // the last sign-in is recorded by the pass redemption (SsoService.exchange), not by the return

    }

    /**
     * Function: fromDeclaredDomain
     *
     * Institution closed to domains: declared email and account managed by the organization (Google: declared {@code hd}).
     */
    private static boolean fromDeclaredDomain(VerifiedIdentity id, TenantSignInConfig cfg) {
        if (!id.managed() || !cfg.domains().contains(SignInDomains.domainOf(id.email()))) return false;
        return !"google".equals(id.provider()) || (id.hostedDomain() != null && cfg.domains().contains(id.hostedDomain().toLowerCase()));
    }

    private static void requireActive(UserAccount account) {
        if (account.status() == UserStatusView.ACTIVE) return;
        throw new SsoFailure(account.status() == UserStatusView.PENDING ? "pending" : "suspended");   // cualquier otro estado: cerrado
    }

    private UserAccount create(VerifiedIdentity id) {
        try {
            return accounts.createFromProvider(new NewUserFromProvider(id.email(), id.name(), null));
        } catch (DomainException e) {
            if (e.code() == ErrorCode.PLAN_LIMIT_REACHED) throw new SsoFailure("no_seats");
            if (e.code() == ErrorCode.CONFLICT) throw SsoFailure.failed("account created concurrently");
            throw e;
        }
    }

    /**
     * Function: link
     *
     * The unique indexes (provider, identifier) and (account, provider) stop the race between two simultaneous sign-ins.
     */
    private ExternalIdentity link(UUID userId, VerifiedIdentity id) {
        try {
            return links.saveAndFlush(new ExternalIdentity(userId, id.provider(), id.subject(), id.email()));
        } catch (DataIntegrityViolationException e) {
            // (provider, identifier): another sign-in by the same person won the race, retrying works; (account, provider): the
            // account already has another identity from this provider
            if (violates(e, "user_external_identity_subject_uq")) throw SsoFailure.failed("concurrent link of the same identity");
            throw new SsoFailure("linked_elsewhere");
        }
    }

    private static boolean violates(Throwable e, String constraint) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException c && constraint.equals(c.getConstraintName())) return true;
            if (t.getMessage() != null && t.getMessage().contains(constraint)) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }
}
