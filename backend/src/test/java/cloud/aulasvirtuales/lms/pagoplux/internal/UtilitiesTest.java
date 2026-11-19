package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Utilidades del pedido de pago: desglose de impuesto, descripción del Paybox y HMAC de la identificación (spec §4.2 y §4.7). */
class UtilitiesTest {

    private static PagoPluxProperties props(String pepper) {
        return new PagoPluxProperties(pepper, true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30));
    }

    @Test
    void splitBase0() {
        AmountSplitter.Split s = AmountSplitter.split(2500, "BASE0");

        assertThat(s.base0Cents()).isEqualTo(2500);
        assertThat(s.base12Cents()).isZero();
    }

    @Test
    void splitBase12() {
        AmountSplitter.Split s = AmountSplitter.split(2500, "BASE12");

        assertThat(s.base0Cents()).isZero();
        assertThat(s.base12Cents()).isEqualTo(2500);
    }

    @Test
    void unknownTaxModeIsRejected() {
        assertThatThrownBy(() -> AmountSplitter.split(2500, "BASE15")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("BASE15");
        assertThatThrownBy(() -> AmountSplitter.split(2500, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sanitizerRemovesAmpersandAndEquals() {
        String clean = DescriptionSanitizer.clean("Plan A&B=1");

        assertThat(clean).doesNotContain("&").doesNotContain("=");
        assertThat(clean).isEqualTo("Plan AB1");
    }

    @Test
    void sanitizerCollapsesWhitespaceAndTrims() {
        assertThat(DescriptionSanitizer.clean("  Plan \t Básico \n mensual  ")).isEqualTo("Plan Básico mensual");
        assertThat(DescriptionSanitizer.clean("Plan & = básico")).isEqualTo("Plan básico");
        assertThat(DescriptionSanitizer.clean(null)).isEmpty();
    }

    @Test
    void sanitizerTruncatesTo120() {
        String clean = DescriptionSanitizer.clean("x".repeat(300));

        assertThat(clean).hasSize(120);
        // el recorte no deja un espacio al final ni parte un par suplente
        assertThat(DescriptionSanitizer.clean("a".repeat(119) + " b")).isEqualTo("a".repeat(119));
        String emoji = "😀";
        assertThat(DescriptionSanitizer.clean("a".repeat(119) + emoji)).isEqualTo("a".repeat(119));
        assertThat(DescriptionSanitizer.clean("a".repeat(118) + emoji)).isEqualTo("a".repeat(118) + emoji);
    }

    @Test
    void hashIsStableAndPepperDependent() {
        IdentificationHasher a = new IdentificationHasher(props("pimienta-a"));
        IdentificationHasher b = new IdentificationHasher(props("pimienta-b"));

        String h = a.hash("1710034065");

        // HMAC-SHA256 en hexadecimal minúsculo: 64 caracteres
        assertThat(h).matches("[0-9a-f]{64}");
        assertThat(a.hash("1710034065")).isEqualTo(h);
        assertThat(a.hash("1710034066")).isNotEqualTo(h);
        assertThat(b.hash("1710034065")).isNotEqualTo(h);
    }

    @Test
    void hashMatchesTheHmacSha256Reference() {
        // vector conocido de RFC 4231 (caso 2): clave «Jefe», mensaje «what do ya want for nothing?»
        assertThat(new IdentificationHasher(props("Jefe")).hash("what do ya want for nothing?"))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void hashWithoutPepperFailsInsteadOfHashingWithAnEmptyKey() {
        IdentificationHasher none = new IdentificationHasher(props(""));

        assertThatThrownBy(() -> none.hash("1710034065")).isInstanceOf(IllegalStateException.class).hasMessageContaining("hash-pepper");
    }
}
