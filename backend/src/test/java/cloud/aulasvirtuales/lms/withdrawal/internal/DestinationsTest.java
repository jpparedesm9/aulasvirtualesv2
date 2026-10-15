package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DestinationsTest {

    private final Destinations destinations = new Destinations(JsonMapper.builder().build());

    static Destinations.Input paypal(String email) { return new Destinations.Input(email, null, null, null, null, null, null); }

    static Destinations.Input bank(String account) {
        return new Destinations.Input(null, " Instituto Andino ", "Banco del Pacífico", "ec", "SAVINGS", account, "1790012345001");
    }

    @Test
    void paypalIsLowercasedAndHintedWithoutTheFullAddress() {
        Destination d = destinations.normalize(WithdrawalMethod.PAYPAL, paypal(" Pagos@Instituto.TEST "));
        assertThat(d.paypalEmail()).isEqualTo("pagos@instituto.test");
        assertThat(d.accountNumber()).isNull();
        assertThat(Destinations.hint(d)).isEqualTo("pa***@instituto.test");
        assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal("a@b.co")))).isEqualTo("a***@b.co");
    }

    /** F2: la pista cabe siempre en la columna (≤ 80, CHECK de V31), también con la dirección válida más larga. */
    @Test
    void hintAlwaysFitsTheColumnEvenForTheLongestValidAddress() {
        String email = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(53) + ".com";
        assertThat(email).hasSize(250);
        Destination d = destinations.normalize(WithdrawalMethod.PAYPAL, paypal(email));
        String hint = Destinations.hint(d);
        assertThat(hint.length()).isBetween(1, 80);
        assertThat(hint).startsWith("a…").endsWith("d".repeat(10) + ".com").doesNotContain("a".repeat(2));
        // una dirección corta conserva la pista de siempre
        assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal("pagos@instituto.test")))).isEqualTo("pa***@instituto.test");
        String fits = "pagos@" + "e".repeat(60) + ".com";   // 5 + «***» + 65 = 73 caracteres: sin recortar
        assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal(fits)))).isEqualTo("pa***@" + "e".repeat(60) + ".com");
    }

    /**
     * F2 (reparación): la pista nunca lanza y siempre cabe en 80 para cualquier división válida entre parte local y dominio, en
     * particular con «@dominio» de 74 a 80 caracteres (antes, con 76 o 77, el recorte salía del rango: 500).
     */
    @Test
    void hintNeverThrowsAndAlwaysFitsForEveryLocalAndDomainSplit() {
        for (int domainLen = 74; domainLen <= 80; domainLen++) {          // longitud de «@dominio»
            for (int localLen = 1; localLen <= 64; localLen++) {
                String email = "a".repeat(localLen) + "@" + domain(domainLen - 1);
                Destination d = destinations.normalize(WithdrawalMethod.PAYPAL, paypal(email));
                String hint = Destinations.hint(d);
                assertThat(hint.length()).as(email).isBetween(1, 80);
            }
        }
        String reported = "ab@" + "a".repeat(61) + "." + "b".repeat(10) + ".com";   // caso del revisor: «@dominio» de 77
        assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal(reported)))).hasSizeLessThanOrEqualTo(80).startsWith("a…");
        assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal("a@b.co")))).isEqualTo("a***@b.co");   // la más corta (6)
        for (int total = 7; total <= 254; total++) {                       // toda longitud válida, con el dominio más largo posible
            int localLen = Math.min(64, Math.max(1, total - 6));
            String email = "a".repeat(localLen) + "@" + domain(total - localLen - 1);
            assertThat(email).hasSize(total);
            assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal(email))).length()).as(email).isBetween(1, 80);
        }
    }

    /** Dominio válido de exactamente {@code len} (≥ 5) caracteres: etiquetas de hasta 63 separadas por puntos y TLD «com». */
    private static String domain(int len) {
        int n = len - 4;                                                   // sin «.com»
        StringBuilder sb = new StringBuilder();
        while (n > 63) {
            int take = n - 63 == 1 ? 61 : 62;                              // la última etiqueta nunca queda vacía
            sb.append("b".repeat(take)).append('.');
            n -= take + 1;
        }
        return sb.append("b".repeat(n)).append(".com").toString();
    }

    @Test
    void bankIsNormalizedAndOnlyTheLastFourCharactersAreHinted() {
        Destination d = destinations.normalize(WithdrawalMethod.BANK, bank("2201 3344-5566"));
        assertThat(d.accountNumber()).isEqualTo("220133445566");
        assertThat(d.country()).isEqualTo("EC");
        assertThat(d.holderName()).isEqualTo("Instituto Andino");
        assertThat(d.paypalEmail()).isNull();
        assertThat(Destinations.hint(d)).isEqualTo("···· 5566");
    }

    @Test
    void rejectsMissingOrMalformedFieldsNamingTheFieldButNeverTheValue() {
        assertField(() -> destinations.normalize(WithdrawalMethod.PAYPAL, paypal("no-es-correo")), "destination.paypalEmail");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK, bank("12")), "destination.accountNumber");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK,
                new Destinations.Input(null, "Ana Pérez", "Banco", "ECU", "SAVINGS", "12345678", "0102030405")), "destination.country");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK,
                new Destinations.Input(null, "Ana Pérez", "Banco", "EC", "CREDIT", "12345678", "0102030405")), "destination.accountType");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK,
                new Destinations.Input(null, "A", "Banco", "EC", "SAVINGS", "12345678", "0102030405")), "destination.holderName");
        assertField(() -> destinations.normalize(null, paypal("a@b.co")), "method");
    }

    private static void assertField(ThrowingCallable call, String field) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(e.properties()).containsEntry("field", field);
            assertThat(e.properties().toString()).doesNotContain("12345678").doesNotContain("no-es-correo");
        });
    }

    @Test
    void jsonRoundTripsAndToStringNeverShowsTheData() {
        Destination d = destinations.normalize(WithdrawalMethod.BANK, bank("220133445566"));
        assertThat(destinations.fromJson(destinations.toJson(d))).isEqualTo(d);
        assertThat(d.toString()).doesNotContain("220133445566").doesNotContain("Instituto");
        assertThat(bank("220133445566").toString()).doesNotContain("220133445566");
    }
}
