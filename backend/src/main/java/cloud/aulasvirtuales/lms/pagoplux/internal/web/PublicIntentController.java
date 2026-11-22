package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentCreated;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.ClaimBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.IntentBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.IntentStatusView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PublicIntentController
 *
 * Payment order without a session (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 and §5), resolved by the institution's
 * host (never by the body). Creating is only valid for {@code MEMBERSHIP} (the public sign-up): the order carries no user and it is the
 * membership's consumer that requires the subscription to be a recent {@code PENDING} of this institution. Querying the state and claiming
 * the transaction use the order's random id and only within its institution. The per-IP per-minute cap on creation is in
 * {@code RateLimitFilter}; the permission for {@code /api/public/**} is given by {@code SecurityConfig}, like that of the public
 * membership.
 */
@RestController
@RequestMapping("/api/public/pagoplux")
public class PublicIntentController {

    private final IntentService intents;
    private final SettlementService settlement;

    public PublicIntentController(IntentService intents, SettlementService settlement) {
        this.intents = intents;
        this.settlement = settlement;
    }

    @PostMapping("/intents")
    public IntentCreated create(@Valid @RequestBody IntentBody body) {
        UUID tenantId = tenant();
        if (!"MEMBERSHIP".equals(body.purpose())) throw new DomainException(ErrorCode.FORBIDDEN);
        return intents.create(body.toCommand(tenantId, null));
    }

    @GetMapping("/intents/{id}")
    public IntentStatusView status(@PathVariable UUID id) { return IntentStatusView.of(intents.status(tenant(), id)); }

    /**
     * Browser claim after paying (spec §4.4, step 4): exact path, without a variable, for {@code RateLimitFilter}'s per-IP cap. 422 with an
     * invalid body, 404 if the order does not belong to the host's institution, 409 if the transaction belongs to another order. It answers
     * the order's public state (without the internal note).
     */
    @PostMapping("/claim")
    public IntentStatusView claim(@Valid @RequestBody ClaimBody body) {
        return IntentStatusView.of(settlement.claim(tenant(), body.intentId(), body.transactionId()));
    }

    /** On a platform host there is no institution: 404, like the public membership. */
    private static UUID tenant() {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        return TenantContext.require();
    }
}
