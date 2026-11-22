package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.util.Locale;

/**
 * Class: Money
 *
 * «USD 12.34» / «USD -0.50» for error messages, notices and emails (the frontend formats with Intl).
 */
final class Money {
    private Money() { }

    /**
     * Function: usd
     *
     * Formats cents as dollars with two decimals and a period, without depending on the locale.
     *
     * Parameters:
     *
     *    cents - Amount in cents; may be negative.
     *
     * Returns:
     *
     *    Text like {@code USD 12.34}.
     */
    static String usd(long cents) {
        long abs = Math.abs(cents);
        return String.format(Locale.ROOT, "USD %s%d.%02d", cents < 0 ? "-" : "", abs / 100, abs % 100);
    }
}
