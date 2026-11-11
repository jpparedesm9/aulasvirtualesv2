package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;

class CancelReasonTest {

    @Test
    void aMemberReasonIsOptionalAndItsTextIsTrimmed() {
        assertThat(CancelReason.member(null, null)).isEqualTo(new CancelReason(null, null));
        assertThat(CancelReason.member("", "   ")).isEqualTo(new CancelReason(null, null));
        assertThat(CancelReason.member("PRICE", "  caro  ")).isEqualTo(new CancelReason("PRICE", "caro"));
        for (String code : new String[] {"PRICE", "NOT_USING", "CONTENT", "TECHNICAL", "OTHER"}) {
            assertThat(CancelReason.member(code, null).code()).isEqualTo(code);
        }
        assertThat(CancelReason.member(null, "  " + "x".repeat(500) + "  ").text()).hasSize(500);
    }

    @Test
    void anUnknownCodeOrATextOver500CharactersIsAValidationError() {
        assertThatThrownBy(() -> CancelReason.member("BOGUS", null)).isInstanceOfSatisfying(DomainException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
        assertThatThrownBy(() -> CancelReason.member("price", null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> CancelReason.member(null, "x".repeat(501))).isInstanceOfSatisfying(DomainException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }

    @Test
    void thePlanReasonHasItsOwnList() {
        for (String code : new String[] {"PRICE", "NOT_USING", "MISSING_FEATURE", "SWITCHING", "OTHER"}) {
            assertThat(CancelReason.plan(code, null).code()).isEqualTo(code);
        }
        assertThat(CancelReason.plan("", "  ")).isEqualTo(CancelReason.NONE);
        assertThatThrownBy(() -> CancelReason.plan("CONTENT", null)).isInstanceOfSatisfying(DomainException.class,   // código solo de membresías
                e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }
}
