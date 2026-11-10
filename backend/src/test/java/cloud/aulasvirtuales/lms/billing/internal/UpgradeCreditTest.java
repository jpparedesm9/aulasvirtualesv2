package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Crédito de una subida de plan: lo que queda del plan vigente, convertido en días del nuevo (redondeo a la baja). */
class UpgradeCreditTest {

    Instant now = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void annualBasicWithElevenMonthsLeftBuys49DaysOfAnnualCampus() {
        UpgradeCredit c = UpgradeCredit.of(25_000, 365, now.plus(Duration.ofDays(334)), 169_000, 365, now);
        assertThat(c.creditCents()).isEqualTo(22_877);   // 25 000 × 334 / 365
        assertThat(c.freeDays()).isEqualTo(49);
    }

    @Test
    void lessThanOneDayOfCreditChargesNow() {
        assertThat(UpgradeCredit.of(2_500, 30, now.plus(Duration.ofHours(6)), 16_900, 30, now).freeDays()).isZero();
    }

    @Test
    void pastOrMissingNextBillingGivesNothing() {   // Review Focus 4
        assertThat(UpgradeCredit.of(2_500, 30, now.minusSeconds(1), 16_900, 30, now)).isEqualTo(UpgradeCredit.NONE);
        assertThat(UpgradeCredit.of(2_500, 30, null, 16_900, 30, now)).isEqualTo(UpgradeCredit.NONE);
    }

    @Test
    void monthlyToAnnualConvertsAtTheNewDailyPrice() {
        // 30 días de Básico mensual (2 500) a Pro anual (59 000 / 365 por día): 2 500 × 365 / 59 000 = 15,46 ⇒ 15 días
        UpgradeCredit c = UpgradeCredit.of(2_500, 30, now.plus(Duration.ofDays(30)), 59_000, 365, now);
        assertThat(c.creditCents()).isEqualTo(2_500);
        assertThat(c.freeDays()).isEqualTo(15);
    }
}
