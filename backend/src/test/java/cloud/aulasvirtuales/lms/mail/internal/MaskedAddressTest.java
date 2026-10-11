package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MaskedAddressTest {

    @Test
    void keepsFirstLetterAndDomain() {
        assertThat(MaskedAddress.of("ana@example.test")).isEqualTo("a***@example.test");
    }

    @Test
    void withoutUsableAddressReturnsOnlyStars() {
        assertThat(MaskedAddress.of(null)).isEqualTo("***");
        assertThat(MaskedAddress.of("")).isEqualTo("***");
        assertThat(MaskedAddress.of("sin-arroba")).isEqualTo("***");
        assertThat(MaskedAddress.of("@example.test")).isEqualTo("***");
    }

    @Test
    void controlCharactersCannotForgeLogLines() {
        String masked = MaskedAddress.of("a\r\nINFO fake@x.co");

        assertThat(masked).doesNotContain("\r").doesNotContain("\n").isEqualTo("a***@x.co");
        assertThat(MaskedAddress.of("ana@exa\nmple.test ")).isEqualTo("a***@example.test");
    }
}
