package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;

/**
 * Forma canónica de las referencias de {@code PACK} (el código, normalizado como en el checkout de PayPal) y de {@code PLAN}
 * ({@code <código>:<MONTHLY|ANNUAL>}): puras, sin base de datos.
 */
class PagoPluxCanonicalRefTest {

    // canonicalRef no toca las dependencias
    private final PagoPluxPackPurpose pack = new PagoPluxPackPurpose(null, null);
    private final PagoPluxPlanPurpose plan = new PagoPluxPlanPurpose(null, null);

    private static void assertValidation(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }

    @Test
    void packCodeIsNormalizedLikeThePayPalCheckout() {
        assertThat(pack.canonicalRef("AI_1000")).isEqualTo("AI_1000");
        assertThat(pack.canonicalRef("ai_1000")).isEqualTo("AI_1000");
        assertThat(pack.canonicalRef("  Ai_1000\t")).isEqualTo("AI_1000");
        assertThat(pack.canonicalRef("NO_EXISTE")).isEqualTo("NO_EXISTE");   // si existe lo decide la cotización (404 PACK_NOT_FOUND)
        assertValidation(() -> pack.canonicalRef(null));
    }

    @Test
    void planReferenceIsStrippedAndValidatedLikeTheQuote() {
        assertThat(plan.canonicalRef("BASIC:MONTHLY")).isEqualTo("BASIC:MONTHLY");
        assertThat(plan.canonicalRef("  BASIC:ANNUAL \t")).isEqualTo("BASIC:ANNUAL");
        // las mismas referencias mal formadas que rechaza la cotización: el mismo 422
        for (String bad : new String[] {"BASIC", "BASIC:WEEKLY", ":MONTHLY", "BASIC:MONTHLY:X", "BASIC:monthly", "", "   "}) {
            assertValidation(() -> plan.canonicalRef(bad));
        }
        assertValidation(() -> plan.canonicalRef(null));
    }
}
