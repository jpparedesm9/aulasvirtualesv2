package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.util.Locale;

/** «USD 12.34» / «USD -0.50» para mensajes de error, avisos y correos (el frontend formatea con Intl). */
final class Money {
    private Money() { }

    static String usd(long cents) {
        long abs = Math.abs(cents);
        return String.format(Locale.ROOT, "USD %s%d.%02d", cents < 0 ? "-" : "", abs / 100, abs % 100);
    }
}
