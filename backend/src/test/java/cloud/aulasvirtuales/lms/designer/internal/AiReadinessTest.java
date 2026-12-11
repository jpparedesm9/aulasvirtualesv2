package cloud.aulasvirtuales.lms.designer.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiStatus;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlement.Quota;
import cloud.aulasvirtuales.lms.billing.Entitlement.Quotas;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import org.junit.jupiter.api.Test;

/**
 * Class: AiReadinessTest
 *
 * The AI state shown by the designer: the first applicable cause wins (no teacher model, spent allowance, plan without AI), otherwise
 * ready. Pure unit test with test doubles for the AI gateway and the entitlement gate.
 */
class AiReadinessTest {

    private final AiGateway gateway = mock(AiGateway.class);
    private final Entitlements entitlements = mock(Entitlements.class);
    private final AiReadiness readiness = new AiReadiness(gateway, entitlements);

    private static final Quota SPENT = new Quota(10, 10, 0, 0);

    private static Entitlement plan(boolean aiEnabled, boolean quotasEnforced, Quota aiCalls) {
        return new Entitlement("PLAN", PlanKind.TIERED, null, 0, aiEnabled, false, null, null, false, false,
                new Quotas(aiCalls, Quota.UNLIMITED, Quota.UNLIMITED, Quota.UNLIMITED), null, 0, quotasEnforced);
    }

    private void teacherModel(boolean usable) {
        when(gateway.status()).thenReturn(new AiStatus(usable, true, true));
    }

    @Test
    void readyWhenTeacherModelAndPlanAllowIt() {
        teacherModel(true);
        when(entitlements.current()).thenReturn(plan(true, true, new Quota(10, 3, 0, 0)));
        assertThat(readiness.current()).isEqualTo(AiReadiness.State.READY);
    }

    @Test
    void notConfiguredWinsOverEverything() {
        teacherModel(false);
        when(entitlements.current()).thenReturn(plan(false, true, SPENT));
        assertThat(readiness.current()).isEqualTo(AiReadiness.State.NOT_CONFIGURED);
    }

    @Test
    void quotaExhaustedWhenPlanHasAiButAllowanceIsSpent() {
        teacherModel(true);
        when(entitlements.current()).thenReturn(plan(false, true, SPENT));
        assertThat(readiness.current()).isEqualTo(AiReadiness.State.QUOTA_EXHAUSTED);
    }

    @Test
    void notInPlanWhenAiIsOffWithoutQuotaCause() {
        teacherModel(true);
        when(entitlements.current()).thenReturn(plan(false, true, new Quota(10, 3, 0, 0)));
        assertThat(readiness.current()).isEqualTo(AiReadiness.State.NOT_IN_PLAN);

        // a spent allowance that is only measured (not enforced) is not the cause either
        when(entitlements.current()).thenReturn(plan(false, false, SPENT));
        assertThat(readiness.current()).isEqualTo(AiReadiness.State.NOT_IN_PLAN);
    }
}
