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
 * Decide qué cuenta de la institución entra con una identidad verificada de Google o Microsoft (spec §6–§7): un vínculo existente,
 * una cuenta por correo (que se vincula), una cuenta nueva según «quién puede crear cuenta», o un rechazo con su código
 * {@code sso_error}. El bloqueo por intentos de contraseña ni se aplica ni se borra en este camino. No anota {@code last_login_at}:
 * un regreso que nunca se canjea por una sesión no cuenta como ingreso.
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
     * Ejecuta la decisión en una transacción con la institución indicada. Orden: si la institución admite solo dominios declarados y la
     * identidad no es de uno, rechaza; si ya hay vínculo con esa identidad, entra esa cuenta; si no, busca una cuenta por correo (y la
     * vincula); si no existe, crea una cuenta salvo que la institución no permita altas. Una cuenta no activa se rechaza.
     *
     * Parameters:
     *
     *    tenantId - Institución del flujo.
     *    id       - Identidad verificada por el proveedor.
     *    cfg      - Configuración de ingreso de la institución.
     *
     * Returns:
     *
     *    El id de la cuenta que entra.
     *
     * Throws:
     *
     *    SsoFailure con el aviso que corresponde si ninguna cuenta puede entrar.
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
        return userId;   // el último ingreso lo anota el canje del pase (SsoService.exchange), no el regreso

    }

    /**
     * Function: fromDeclaredDomain
     *
     * Institución cerrada a dominios: correo declarado y cuenta administrada por la organización (Google: {@code hd} declarado).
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
     * Los índices únicos (proveedor, identificador) y (cuenta, proveedor) frenan la carrera de dos ingresos a la vez.
     */
    private ExternalIdentity link(UUID userId, VerifiedIdentity id) {
        try {
            return links.saveAndFlush(new ExternalIdentity(userId, id.provider(), id.subject(), id.email()));
        } catch (DataIntegrityViolationException e) {
            // (proveedor, identificador): otro ingreso de la misma persona ganó la carrera, reintentar sirve; (cuenta, proveedor): la
            // cuenta ya tiene otra identidad de este proveedor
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
