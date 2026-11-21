package cloud.aulasvirtuales.lms.pagoplux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;

/** Validador del pagador compartido: mismos códigos, mismos {@code field} y mismos {@code arg} que tenía la creación del pedido. */
class PayerRulesTest {

    private static final PayerData OK = new PayerData("1710034065", "Juan Pérez", "0991234567", "Calle 1", "juan@x.test");

    private static PayerData with(String id, String name, String phone, String address, String email) { return new PayerData(id, name, phone, address, email); }

    @Test
    void validPayerPassesAndComesBackSanitized() {
        PayerData v = PayerRules.validated(with("17-1003406 5", "  Ríos & Asociados ", "099-123=4567", "Av. 6 de Diciembre & Colón", "ana.b@pagador.test"));
        assertThat(v).isEqualTo(new PayerData("1710034065", "Ríos Asociados", "099-1234567", "Av. 6 de Diciembre Colón", "ana.b@pagador.test"));
    }

    @Test
    void identificationIsReturnedNormalized() {
        assertThat(PayerRules.validated(with("17-1003406 5", OK.name(), OK.phone(), OK.address(), OK.email())).identification()).isEqualTo("1710034065");
    }

    @Test
    void invalidIdentificationIsRejected() { assertRejected(with("1710034066", OK.name(), OK.phone(), OK.address(), OK.email()), "identification", "payer.identification"); }

    @Test
    void emptyAfterSanitizingIsRejectedByField() {
        assertRejected(with(OK.identification(), "&=", OK.phone(), OK.address(), OK.email()), "payer.name", "payer.name");
        assertRejected(with(OK.identification(), OK.name(), OK.phone(), "{}<>", OK.email()), "payer.address", "payer.address");
        assertRejected(with(OK.identification(), OK.name(), "&=", OK.address(), OK.email()), "payer.phone", "payer.phone");
        assertRejected(with(OK.identification(), OK.name(), OK.phone(), OK.address(), "{}@x.test"), "payer.email", "payer.email");
    }

    @Test
    void emailThatSanitizingWouldAlterIsRejectedNotCorrected() {
        assertRejected(with(OK.identification(), OK.name(), OK.phone(), OK.address(), "o&brien@x.com"), "payer.email", "payer.email");
        assertRejected(with(OK.identification(), OK.name(), OK.phone(), OK.address(), null), "payer.email", "payer.email");
        assertRejected(with(OK.identification(), OK.name(), OK.phone(), OK.address(), "  "), "payer.email", "payer.email");
        assertThat(PayerRules.validated(with(OK.identification(), OK.name(), OK.phone(), OK.address(), "  juan@x.test ")).email()).isEqualTo("juan@x.test");
    }

    @Test
    void limitsAreTheOnesOfTheRequestBody() {
        assertThat(PayerRules.IDENTIFICATION_MAX).isEqualTo(20);
        assertThat(PayerRules.NAME_MAX).isEqualTo(100);
        assertThat(PayerRules.PHONE_MAX).isEqualTo(20);
        assertThat(PayerRules.ADDRESS_MAX).isEqualTo(200);
        assertThat(PayerRules.EMAIL_MAX).isEqualTo(254);
    }

    private static void assertRejected(PayerData raw, String arg, String field) {
        assertThatThrownBy(() -> PayerRules.validated(raw)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(e.args()).containsExactly(arg);
            assertThat(e.properties()).containsEntry("field", field);
        });
    }
}
