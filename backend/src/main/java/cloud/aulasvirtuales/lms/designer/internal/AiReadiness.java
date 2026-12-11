package cloud.aulasvirtuales.lms.designer.internal;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import org.springframework.stereotype.Component;

/**
 * Class: AiReadiness
 *
 * Whether the class designer could use AI for the current institution right now, and if not, why. It only reads: it neither consumes
 * allowance nor throws, so the draft can always be read and saved. Stage 2 will use this same state to allow or block generation.
 */
@Component
public class AiReadiness {

    /** The AI state of the designer; the first applicable cause wins, in this order. */
    public enum State { READY, NOT_IN_PLAN, QUOTA_EXHAUSTED, NOT_CONFIGURED }

    private final AiGateway gateway;
    private final Entitlements entitlements;

    public AiReadiness(AiGateway gateway, Entitlements entitlements) {
        this.gateway = gateway;
        this.entitlements = entitlements;
    }

    /**
     * Function: current
     *
     * The AI state for the institution in the context.
     *
     * Returns:
     *
     *    {@code NOT_CONFIGURED} when the TEACHER slot has no usable model; {@code QUOTA_EXHAUSTED} when AI is off because the enforced
     *    AI-calls allowance is spent; {@code NOT_IN_PLAN} when AI is off for any other reason; otherwise {@code READY}.
     */
    public State current() {
        if (!gateway.status().teacher()) return State.NOT_CONFIGURED;
        Entitlement plan = entitlements.current();
        if (plan.aiEnabled()) return State.READY;
        return plan.quotasEnforced() && plan.quotas().aiCalls().exhausted() ? State.QUOTA_EXHAUSTED : State.NOT_IN_PLAN;
    }
}
