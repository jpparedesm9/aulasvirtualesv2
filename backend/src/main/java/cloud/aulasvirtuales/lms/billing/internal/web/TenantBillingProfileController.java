package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.Listing;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.Profile;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.Scope;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingProfileDtos.CreateBody;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingProfileDtos.UpdateBody;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Perfiles de facturación guardados (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.3).
 * Controlador propio porque el permiso depende del ámbito: los de la institución ({@code INSTITUTION}) exigen {@code billing:manage},
 * con la misma comprobación de {@code TenantBillingController} ({@code @perm.has('billing:manage')}) evaluada aquí; los personales
 * ({@code PERSONAL}) solo un usuario con sesión de esta institución, y son siempre suyos. Uno de otra institución o personal de otro
 * usuario responde 404 como uno inexistente.
 */
@RestController
@RequestMapping("/api/tenant/billing-profiles")
public class TenantBillingProfileController {

    private static final Expression BILLING_MANAGE = new SpelExpressionParser().parseExpression("@perm.has('" + Capabilities.BILLING_MANAGE + "')");

    private final BillingProfileService profiles;
    private final ApplicationContext context;

    public TenantBillingProfileController(BillingProfileService profiles, ApplicationContext context) {
        this.profiles = profiles;
        this.context = context;
    }

    @GetMapping
    public Listing list(@RequestParam(required = false) String scope) {
        UUID tenantId = tenant();
        Scope s = allowed(scope(scope));
        return profiles.list(tenantId, me().userId(), s);
    }

    @PostMapping
    public Profile create(@RequestBody CreateBody body) {
        UUID tenantId = tenant();
        Scope s = allowed(scope(body.scope()));
        return profiles.create(tenantId, me().userId(), s, body.label(), body.data(), Boolean.TRUE.equals(body.isDefault()),
                Boolean.TRUE.equals(body.consent()));
    }

    @PutMapping("/{id}")
    public Profile update(@PathVariable UUID id, @RequestBody UpdateBody body) {
        UUID tenantId = tenant();
        allowed(profiles.scopeOf(tenantId, me().userId(), id));
        return profiles.update(tenantId, me().userId(), id, body.label(), body.data(), Boolean.TRUE.equals(body.isDefault()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        UUID tenantId = tenant();
        allowed(profiles.scopeOf(tenantId, me().userId(), id));
        profiles.delete(tenantId, me().userId(), id);
    }

    /** La institución del host, con un usuario suyo en sesión: una sesión de plataforma (u otra institución) no tiene perfiles aquí. */
    private static UUID tenant() {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        UUID tenantId = TenantContext.require();
        AuthenticatedPrincipal me = AuthenticatedPrincipal.current();
        if (me.kind() != AuthenticatedPrincipal.Kind.USER || !tenantId.equals(me.tenantId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return tenantId;
    }

    private static AuthenticatedPrincipal me() { return AuthenticatedPrincipal.current(); }

    private static Scope scope(String raw) {
        if (raw != null) {
            for (Scope s : Scope.values()) if (s.name().equals(raw)) return s;
        }
        throw new DomainException(ErrorCode.VALIDATION, "scope").withProperty("field", "scope");
    }

    /** {@code INSTITUTION} exige {@code billing:manage} (403); {@code PERSONAL}, nada más que la sesión. */
    private Scope allowed(Scope scope) {
        if (scope == Scope.INSTITUTION && !canManageBilling()) throw new DomainException(ErrorCode.FORBIDDEN);
        return scope;
    }

    /** El mismo bean y la misma expresión que {@code @PreAuthorize} de {@code TenantBillingController}: nunca lanza, ante la duda deniega. */
    private boolean canManageBilling() {
        StandardEvaluationContext evaluation = new StandardEvaluationContext();
        evaluation.setBeanResolver(new BeanFactoryResolver(context));
        return Boolean.TRUE.equals(BILLING_MANAGE.getValue(evaluation, Boolean.class));
    }
}
