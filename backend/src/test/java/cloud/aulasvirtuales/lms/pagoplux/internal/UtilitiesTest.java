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
    void descriptionAlsoDropsBracesAndAngleBrackets() {
        // las llaves y los ángulos de una plantilla o de una etiqueta no llegan al Paybox; el resto del texto se conserva
        assertThat(DescriptionSanitizer.clean("Plan {{7*7}} <b>Pro</b>")).isEqualTo("Plan 7*7 bPro/b");
        assertThat(DescriptionSanitizer.clean("<script>alert(1)</script>")).isEqualTo("scriptalert(1)/script");
        // los caracteres de control separan como un espacio (no pegan las palabras) y se colapsan
        assertThat(DescriptionSanitizer.clean("Plan\u0000Pro\u0007 \u2028 mensual\u0085")).isEqualTo("Plan Pro mensual");
        // el tope de 120 se conserva, también con lo que se quita
        assertThat(DescriptionSanitizer.clean("<".repeat(50) + "a".repeat(130))).isEqualTo("a".repeat(120));
    }

    @Test
    void paramSanitizerAppliesTheGivenLimit() {
        assertThat(ParamSanitizer.clean("abcdefghij", 5)).isEqualTo("abcde");
        assertThat(ParamSanitizer.clean("abcde", 5)).isEqualTo("abcde");
        assertThat(ParamSanitizer.clean("abc de", 4)).isEqualTo("abc");
        assertThat(ParamSanitizer.clean(null, 5)).isEmpty();
        assertThat(ParamSanitizer.clean("&=<>{}", 5)).isEmpty();
        assertThatThrownBy(() -> ParamSanitizer.clean("abc", 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void paramSanitizerNeverLeavesAHalfSurrogatePair() {
        String emoji = "😀";
        // el corte caería entre las dos mitades del emoji: se queda sin él
        assertThat(ParamSanitizer.clean("abc" + emoji, 4)).isEqualTo("abc");
        // cabe entero: se conserva
        assertThat(ParamSanitizer.clean("ab" + emoji, 4)).isEqualTo("ab" + emoji);
        // una mitad suelta que llegue en la entrada (JSON con un escape suplente aislado) se descarta
        assertThat(ParamSanitizer.clean("a\ud83db\ude00c", 10)).isEqualTo("abc");
    }

    @Test
    void zeroWidthAndDirectionalCharactersAreDropped() {
        // los caracteres de formato (Cf) no se ven: se quitan SIN dejar hueco, así que dos palabras unidas por uno no se separan
        assertThat(ParamSanitizer.clean("Ana\u200bPérez", 100)).isEqualTo("AnaPérez");     // espacio de ancho cero
        assertThat(ParamSanitizer.clean("\u202eabc", 100)).isEqualTo("abc");                // marca direccional (inversión de texto)
        assertThat(ParamSanitizer.clean("\ufeffx", 100)).isEqualTo("x");                    // BOM
        assertThat(ParamSanitizer.clean("a\u200cb\u200dc\u200ed\u2060e\u00adf", 100)).isEqualTo("abcdef");
        // un hueco de verdad entre palabras se conserva, uno solo, aunque lo flanqueen o lo partan caracteres de formato
        assertThat(ParamSanitizer.clean("Ana \u200b Pérez", 100)).isEqualTo("Ana Pérez");
        assertThat(ParamSanitizer.clean("\u200b Ana\u200b \u200bPérez \u200b", 100)).isEqualTo("Ana Pérez");
        // un valor que solo tenía caracteres de formato queda vacío
        assertThat(ParamSanitizer.clean("\u200b\u202e\ufeff", 100)).isEmpty();
        // no cuentan para el tope: este se aplica a lo que queda
        assertThat(ParamSanitizer.clean("\u200b".repeat(50) + "abcdefgh", 5)).isEqualTo("abcde");
        // efecto conocido: también se va el ZWJ que une los emoji de una secuencia (cada uno queda suelto)
        assertThat(ParamSanitizer.clean("👨\u200d👩", 10)).isEqualTo("👨👩");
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
