package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Review Focus 2: la comisión es round(bruto × pct / 100) con .5 hacia arriba, en enteros, y bruto = comisión + neto. */
class WithdrawalMathTest {

    @ParameterizedTest(name = "{0} c al {1} % → comisión {2}, neto {3}")
    @CsvSource({
            "10000, 10, 1000, 9000",              // caso de la spec: $100 → recibe $90
            "1, 10, 0, 1",                        // 0,1 c → 0
            "4, 10, 0, 4",                        // 0,4 c → 0
            "5, 10, 1, 4",                        // 0,5 c → 1 (mitad hacia arriba)
            "15, 10, 2, 13",                      // 1,5 c → 2
            "105, 10, 11, 94",                    // 10,5 c → 11
            "2000, 0, 0, 2000",
            "2000, 100, 2000, 0",
            "100000000, 50, 50000000, 50000000"}) // tope del DTO
    void splitsInIntegersRoundingHalfUp(long gross, int pct, long commission, long net) {
        WithdrawalMath.Split s = WithdrawalMath.split(gross, pct);
        assertThat(s.commissionCents()).isEqualTo(commission);
        assertThat(s.netCents()).isEqualTo(net);
        assertThat(s.commissionCents() + s.netCents()).isEqualTo(gross);
        assertThat(s.commissionPct()).isEqualTo(pct);
    }

    @Test
    void rejectsImpossibleInputsAndOverflowInsteadOfWrapping() {
        assertThatThrownBy(() -> WithdrawalMath.split(0, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WithdrawalMath.split(100, 101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WithdrawalMath.split(100, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WithdrawalMath.split(Long.MAX_VALUE / 10, 50)).isInstanceOf(ArithmeticException.class);
    }
}
