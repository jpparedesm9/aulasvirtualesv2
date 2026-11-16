package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.scorm.internal.PackageProcessor.Budget;
import cloud.aulasvirtuales.lms.scorm.internal.PackageProcessor.ExtractionStop;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import org.junit.jupiter.api.Test;

/** El presupuesto de bytes reales al descomprimir: suma, y corta al pasar el tope del paquete o lo que queda de cuota. */
class PackageBudgetTest {

    @Test
    void sumsUpToBothLimitsInclusive() throws ExtractionStop {
        Budget b = new Budget(100, 100);
        b.add(60);
        b.add(40);
        assertThat(b.total).isEqualTo(100);
        b.add(0);
        assertThat(b.total).isEqualTo(100);
    }

    @Test
    void passingThePackageLimitIsTooLarge() throws ExtractionStop {
        Budget b = new Budget(100, 1_000);
        b.add(100);
        assertThatThrownBy(() -> b.add(1)).isInstanceOfSatisfying(ExtractionStop.class,
                e -> assertThat(e.reason).isEqualTo(Reason.TOO_LARGE));
    }

    @Test
    void passingTheRemainingQuotaIsQuota() throws ExtractionStop {
        Budget b = new Budget(1_000, 100);
        b.add(100);
        assertThatThrownBy(() -> b.add(1)).isInstanceOfSatisfying(ExtractionStop.class,
                e -> assertThat(e.reason).isEqualTo(Reason.QUOTA));
    }

    @Test
    void whenBothArePassedTheSizeLimitWins() {
        Budget b = new Budget(100, 50);
        assertThatThrownBy(() -> b.add(101)).isInstanceOfSatisfying(ExtractionStop.class,
                e -> assertThat(e.reason).isEqualTo(Reason.TOO_LARGE));
    }

    @Test
    void aQuotaOfZeroRejectsTheFirstByte() {
        Budget b = new Budget(100, 0);
        assertThatThrownBy(() -> b.add(1)).isInstanceOfSatisfying(ExtractionStop.class,
                e -> assertThat(e.reason).isEqualTo(Reason.QUOTA));
    }
}
