package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class CancellationTest {

    private static final Instant REQUESTED = Instant.parse("2026-11-10T12:00:00Z");

    /** Cobro tardío: solo el ejecutado DESPUÉS de pedir la baja; el del mismo instante o anterior es legítimo. */
    @Test
    void onlyAChargeExecutedAfterTheRequestIsLate() {
        Cancellation c = new Cancellation(REQUESTED, CancelOrigin.SELF, null, null, null, null, null);
        assertThat(Cancellation.isLateCharge(c, REQUESTED.plusNanos(1000))).isTrue();
        assertThat(Cancellation.isLateCharge(c, REQUESTED)).isFalse();
        assertThat(Cancellation.isLateCharge(c, REQUESTED.minusSeconds(1))).isFalse();
    }

    /** Sin baja registrada (o una marcada antes de registrar la fecha) no hay cobro tardío posible. */
    @Test
    void withoutARequestDateNoChargeIsLate() {
        assertThat(Cancellation.isLateCharge(null, REQUESTED)).isFalse();
        assertThat(Cancellation.isLateCharge(new Cancellation(null, null, null, null, null, null, null), REQUESTED)).isFalse();
    }
}
