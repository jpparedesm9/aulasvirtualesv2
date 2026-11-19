package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;

/**
 * Forma canónica de la referencia de {@code MEMBERSHIP} (el id de la {@code member_subscription}): pura, sin base de datos. Todas las grafías
 * que {@code UUID.fromString} acepta para un mismo id dan la misma cadena; así el tope por referencia no se esquiva con variantes.
 */
class MembershipPagoPluxCanonicalRefTest {

    private static final String SUB = "0a1b2c3d-0000-4000-8000-00000000000a";

    // canonicalRef no toca las dependencias
    private final MembershipPagoPluxPurpose purpose = new MembershipPagoPluxPurpose(null, null, null);

    @Test
    void everySpellingOfOneIdGivesTheLowerCaseCanonicalForm() {
        assertThat(purpose.canonicalRef(SUB)).isEqualTo(SUB);
        assertThat(purpose.canonicalRef("0A1B2C3D-0000-4000-8000-00000000000A")).isEqualTo(SUB);
        assertThat(purpose.canonicalRef("a1b2c3d-0-4000-8000-a")).isEqualTo(SUB);
        assertThat(purpose.canonicalRef("  " + SUB + "\t")).isEqualTo(SUB);
        assertThat(purpose.canonicalRef("0a1B2c3D-0-4000-8000-0A")).isEqualTo(SUB);
    }

    @Test
    void anUnparseableReferenceIsTheSame422AsTheQuoteWithoutTheValue() {
        for (String bad : new String[] {null, "", "   ", "no-es-un-uuid", "0a1b2c3d-0000-4000-8000-00000000000a-extra", "g-0-0-0-0"}) {
            assertThatThrownBy(() -> purpose.canonicalRef(bad)).isInstanceOfSatisfying(DomainException.class, e -> {
                assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
                assertThat(e.args()).containsExactly("ref");
                assertThat(e.getMessage()).doesNotContain("no-es-un-uuid").doesNotContain("extra");
            });
        }
    }
}
