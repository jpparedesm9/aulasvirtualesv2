package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentCreated;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.IntentBody;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: TenantIntentController
 *
 * Payment order from a signed-in user (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 and §5). {@code PLAN} and
 * {@code PACK} are charged by the institution to the platform and require {@code billing:manage}, with the same check as
 * {@code TenantBillingController} ({@code @perm.has('billing:manage')}) but evaluated here per purpose: the membership only asks for a
 * signed-in user of this institution. The per-IP per-minute limit is in {@code RateLimitFilter}.
 */
@RestController
@RequestMapping("/api/tenant/pagoplux/intents")
public class TenantIntentController {

    private static final Expression BILLING_MANAGE = new SpelExpressionParser().parseExpression("@perm.has('" + Capabilities.BILLING_MANAGE + "')");

    private final IntentService intents;
    private final ApplicationContext context;

    public TenantIntentController(IntentService intents, ApplicationContext context) {
        this.intents = intents;
        this.context = context;
    }

    @PostMapping
    public IntentCreated create(@Valid @RequestBody IntentBody body) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        UUID tenantId = TenantContext.require();
        AuthenticatedPrincipal me = AuthenticatedPrincipal.current();
        // the payer is a user of the host's institution: a platform session (or another institution's) does not pay here
        if (me.kind() != AuthenticatedPrincipal.Kind.USER || !tenantId.equals(me.tenantId())) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!"MEMBERSHIP".equals(body.purpose()) && !canManageBilling()) throw new DomainException(ErrorCode.FORBIDDEN);
        return intents.create(body.toCommand(tenantId, me.userId()));
    }

    /** The same bean and the same expression as {@code TenantBillingController}'s {@code @PreAuthorize}: it never throws, when in doubt it denies. */
    private boolean canManageBilling() {
        StandardEvaluationContext evaluation = new StandardEvaluationContext();
        evaluation.setBeanResolver(new BeanFactoryResolver(context));
        return Boolean.TRUE.equals(BILLING_MANAGE.getValue(evaluation, Boolean.class));
    }
}
