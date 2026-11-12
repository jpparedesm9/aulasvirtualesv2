package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** La espera de la cola de emisión tras un fallo: se duplica desde 30 s y se queda en una hora. */
class CertificateRetryDelayTest {

    @Test
    void doublesFromThirtySecondsUpToAnHour() {
        assertThat(IntStream.rangeClosed(0, 8).mapToObj(CertificateJobs::retryDelay).toList()).containsExactly(
                Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2), Duration.ofMinutes(4), Duration.ofMinutes(8),
                Duration.ofMinutes(16), Duration.ofMinutes(32), Duration.ofHours(1), Duration.ofHours(1));
        assertThat(CertificateJobs.retryDelay(1_000)).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void theBudgetOutlastsADay() {
        assertThat(CertificateJobs.RETRY_BUDGET).isGreaterThanOrEqualTo(Duration.ofHours(24));
    }
}
