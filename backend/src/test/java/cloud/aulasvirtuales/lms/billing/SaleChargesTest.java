package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SaleChargesTest {

    @Test
    void feeFromTheEventAndCommissionOnGross() {
        assertThat(SaleCharges.of(1000, 84, 0, 10)).isEqualTo(new SaleCharges(84, false, 10, 100));
        assertThat(SaleCharges.of(1000, 84, 0, 10).netCents(1000)).isEqualTo(816);
    }

    @Test
    void missingNegativeOrOversizedFeeIsEstimated() {   // Review Focus 1
        assertThat(SaleCharges.of(1000, null, 84, 10)).isEqualTo(new SaleCharges(84, true, 10, 100));
        assertThat(SaleCharges.of(1000, -5, 84, 10).feeEstimated()).isTrue();
        assertThat(SaleCharges.of(1000, 1001, 84, 10).feeEstimated()).isTrue();
    }

    @Test
    void feePlusCommissionNeverExceedGross() {
        assertThat(SaleCharges.of(100, 95, 0, 10)).isEqualTo(new SaleCharges(95, false, 10, 5));
        assertThat(SaleCharges.of(20, null, 31, 10)).isEqualTo(new SaleCharges(20, true, 10, 0));   // estimación recortada al bruto
    }

    @Test
    void commissionRoundsHalfUp() { assertThat(SaleCharges.of(995, 0, 0, 5).commissionCents()).isEqualTo(50); }
}
