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
 * Decide qué cuenta de la institución entra con una identidad verificada de Google o Microsoft (spec §6–§7): un vínculo existente,
 * una cuenta por correo (que se vincula), una cuenta nueva según «quién puede crear cuenta», o un rechazo con su código
 * {@code sso_error}. El bloqueo por intentos de contraseña ni se aplica ni se borra en este camino.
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

    /** Id de la cuenta que entra; lanza {@link SsoFailure} con el aviso que corresponde si ninguna puede. */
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
            Optional<UserAccount> byEmail = accounts.findByLogin(id.email());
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
        accounts.touchLastLogin(userId);
        return userId;
    }

    /** Institución cerrada a dominios: correo declarado y cuenta administrada por la organización (Google: {@code hd} declarado). */
    private static boolean fromDeclaredDomain(VerifiedIdentity id, TenantSignInConfig cfg) {
        if (!id.managed() || !cfg.domains().contains(SignInDomains.domainOf(id.email()))) return false;
        return !"google".equals(id.provider()) || (id.hostedDomain() != null && cfg.domains().contains(id.hostedDomain().toLowerCase()));
    }

    private static void requireActive(UserAccount account) {
        if (account.status() == UserStatusView.SUSPENDED) throw new SsoFailure("suspended");
        if (account.status() == UserStatusView.PENDING) throw new SsoFailure("pending");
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

    /** Los índices únicos (proveedor, identificador) y (cuenta, proveedor) frenan la carrera de dos ingresos a la vez. */
    private ExternalIdentity link(UUID userId, VerifiedIdentity id) {
        try {
            return links.saveAndFlush(new ExternalIdentity(userId, id.provider(), id.subject(), id.email()));
        } catch (DataIntegrityViolationException e) {
            throw new SsoFailure("linked_elsewhere");
        }
    }
}
