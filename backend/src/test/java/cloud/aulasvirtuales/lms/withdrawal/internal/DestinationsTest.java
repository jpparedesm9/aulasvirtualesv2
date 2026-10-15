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
