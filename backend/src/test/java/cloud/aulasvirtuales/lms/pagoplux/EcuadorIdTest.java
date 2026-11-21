package cloud.aulasvirtuales.lms.pagoplux;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.pagoplux.EcuadorId.Kind;
import org.junit.jupiter.api.Test;

/** Validación de la cédula y de los RUC (specs docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2 y 2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.4). */
class EcuadorIdTest {

    @Test
    void validIdentityCardPasses() {
        assertThat(EcuadorId.isValid("1710034065")).isTrue();
    }

    @Test
    void wrongCheckDigitFails() {
        assertThat(EcuadorId.isValid("1710034066")).isFalse();
    }

    @Test
    void naturalPersonRucIsIdentityCardPlusAnyEstablishmentButZero() {
        assertThat(EcuadorId.isValid("1710034065001")).isTrue();
        // el RUC lleva la cédula completa: con un dígito verificador malo no vale; el establecimiento puede ser cualquiera salvo 000
        assertThat(EcuadorId.isValid("1710034066001")).isFalse();
        assertThat(EcuadorId.isValid("1710034065002")).isTrue();
        assertThat(EcuadorId.isValid("1710034065000")).isFalse();
    }

    @Test
    void kindTellsTheRecognizedType() {
        assertThat(EcuadorId.kind("1710034065")).contains(Kind.CEDULA);
        assertThat(EcuadorId.kind("1710034065001")).contains(Kind.RUC_NATURAL);
        assertThat(EcuadorId.kind("1710034065002")).contains(Kind.RUC_NATURAL);
        assertThat(EcuadorId.kind("1710034065000")).isEmpty();
        assertThat(EcuadorId.kind("1791234561001")).contains(Kind.RUC_COMPANY);
        assertThat(EcuadorId.kind("1791234562001")).isEmpty();                    // verificador erróneo
        assertThat(EcuadorId.kind("1791234561000")).isEmpty();
        assertThat(EcuadorId.kind("1760001200001")).contains(Kind.RUC_PUBLIC);
        assertThat(EcuadorId.kind("1760001200000")).isEmpty();
        assertThat(EcuadorId.kind(" 179-1234561 001 ")).contains(Kind.RUC_COMPANY);
        assertThat(EcuadorId.kind(null)).isEmpty();
    }

    @Test
    void companyAndPublicRucNeedValidProvinceAndCheckDigit() {
        assertThat(EcuadorId.kind("9991234561001")).isEmpty();      // provincia 99
        assertThat(EcuadorId.kind("1760001210001")).isEmpty();      // verificador público erróneo
        assertThat(EcuadorId.kind("179123456100")).isEmpty();       // 12 dígitos
        assertThat(EcuadorId.kind("17912345610010")).isEmpty();     // 14 dígitos
    }

    @Test
    void checkValueTenIsNeverValid() {
        // sociedad: 1·4 + 7·3 + 9·2 + 0 + 0 + 0 + 0 + 0 + 1·2 = 45; 45 mod 11 = 1 → 11 − 1 = 10, que no cabe en el décimo dígito
        for (char tenth = '0'; tenth <= '9'; tenth++) assertThat(EcuadorId.kind("179000001" + tenth + "001")).isEmpty();
        // pública: 1·3 + 7·2 + 6·7 + 0 + 0 + 0 + 0 + 4·2 = 67; 67 mod 11 = 1 → 10, que no cabe en el noveno dígito
        for (char ninth = '0'; ninth <= '9'; ninth++) assertThat(EcuadorId.kind("17600004" + ninth + "0001")).isEmpty();
    }

    @Test
    void matchesRequiresTheChosenTypeToMatchTheRecognizedOne() {
        assertThat(EcuadorId.matches("CEDULA", "1710034065")).isTrue();
        assertThat(EcuadorId.matches("CEDULA", "1791234561001")).isFalse();
        assertThat(EcuadorId.matches("CEDULA", "1710034065001")).isFalse();
        assertThat(EcuadorId.matches("RUC", "1791234561001")).isTrue();
        assertThat(EcuadorId.matches("RUC", "1710034065001")).isTrue();
        assertThat(EcuadorId.matches("RUC", "1760001200001")).isTrue();
        assertThat(EcuadorId.matches("RUC", "1710034065")).isFalse();
        assertThat(EcuadorId.matches("OTRO", "1710034065")).isFalse();
        assertThat(EcuadorId.matches(null, "1710034065")).isFalse();
    }

    @Test
    void unknownProvinceFails() {
        assertThat(EcuadorId.isValid("9910034065")).isFalse();
    }

    @Test
    void provincesAreOneToTwentyFourOrThirty() {
        // 30 es el código de los ecuatorianos nacidos en el exterior; 00 y 25 no existen
        assertThat(EcuadorId.isValid(withCheckDigit("300003406"))).isTrue();
        assertThat(EcuadorId.isValid(withCheckDigit("000003406"))).isFalse();
        assertThat(EcuadorId.isValid(withCheckDigit("250003406"))).isFalse();
    }

    @Test
    void thirdDigitMustBeBelowSix() {
        assertThat(EcuadorId.isValid(withCheckDigit("176003406"))).isFalse();
        assertThat(EcuadorId.isValid(withCheckDigit("175003406"))).isTrue();
    }

    @Test
    void wrongLengthOrNonDigitsFail() {
        assertThat(EcuadorId.isValid("171003406")).isFalse();
        assertThat(EcuadorId.isValid("abc")).isFalse();
        assertThat(EcuadorId.isValid("171003406a")).isFalse();
        assertThat(EcuadorId.isValid("17100340650")).isFalse();
        assertThat(EcuadorId.isValid("")).isFalse();
        assertThat(EcuadorId.isValid(null)).isFalse();
    }

    @Test
    void normalizeStripsSpacesAndHyphens() {
        assertThat(EcuadorId.normalize(" 171-0034065 ")).isEqualTo("1710034065");
        assertThat(EcuadorId.normalize("171 003 4065 001")).isEqualTo("1710034065001");
        assertThat(EcuadorId.normalize(null)).isEmpty();
        // la validación normaliza primero
        assertThat(EcuadorId.isValid(" 171-0034065 ")).isTrue();
    }

    /** Los nueve primeros dígitos más el dígito verificador que les corresponde (módulo 10, coeficientes 2,1,2,1,2,1,2,1,2). */
    private static String withCheckDigit(String nine) {
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            int p = (nine.charAt(i) - '0') * (i % 2 == 0 ? 2 : 1);
            sum += p > 9 ? p - 9 : p;
        }
        return nine + (10 - sum % 10) % 10;
    }
}
