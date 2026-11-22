package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The minimum withdrawal never breaks the settings read: only a readable, non-negative number replaces the default. */
class WithdrawalSettingsTest {

    @Test
    void usesTheConfiguredMinimum() {
        assertThat(WithdrawalSettings.minCents("5000")).isEqualTo(5_000L);
        assertThat(WithdrawalSettings.minCents(" 0 ")).isZero();
    }

    @Test
    void fallsBackToTheDefaultWhenAbsentUnreadableOrNegative() {
        assertThat(WithdrawalSettings.minCents(null)).isEqualTo(WithdrawalSettings.DEFAULT_MIN_CENTS);
        assertThat(WithdrawalSettings.minCents("")).isEqualTo(WithdrawalSettings.DEFAULT_MIN_CENTS);
        assertThat(WithdrawalSettings.minCents("20,00")).isEqualTo(WithdrawalSettings.DEFAULT_MIN_CENTS);
        assertThat(WithdrawalSettings.minCents("-1")).isEqualTo(WithdrawalSettings.DEFAULT_MIN_CENTS);
    }
}
