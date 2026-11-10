package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;

class PayPalOutageTest {

    /** Solo un rechazo propio de la fila (4xx o reembolso fallido) no cuenta como caída de PayPal. */
    @Test
    void onlyARowSpecificRefusalIsNotAnOutage() {
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 400))).isFalse();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 422))).isFalse();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("refundState", "failed"))).isFalse();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 500))).isTrue();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 503))).isTrue();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR))).isTrue();   // sin respuesta / tiempo agotado
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED))).isTrue();
        assertThat(PayPalGateway.outage(new IllegalStateException("bd"))).isTrue();
    }

    /** Límite de peticiones (429) y tiempo agotado del lado de PayPal (408) son caídas: cuentan para el tope de fallos seguidos. */
    @Test
    void throttlingAndRequestTimeoutAreAnOutage() {
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 429))).isTrue();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 408))).isTrue();
        assertThat(PayPalGateway.outage(new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("status", 404))).isFalse();
    }
}
