package cloud.aulasvirtuales.lms.billing.internal;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;

/**
 * Crédito de una subida de plan: el valor no consumido del plan vigente (días hasta su próximo cobro × su precio diario de catálogo)
 * convertido en días del plan nuevo a su precio diario, redondeado a la baja. Mes = 30 días, año = 365. El crédito se redondea al
 * centavo más cercano y los días se calculan sobre ese crédito, de modo que lo que se muestra y lo que se aplica coinciden.
 */
public record UpgradeCredit(long creditCents, long freeDays) {

    public static final UpgradeCredit NONE = new UpgradeCredit(0, 0);
    private static final long SECONDS_PER_DAY = 86_400;

    /**
     * @param nextBilling próximo cobro de la suscripción vigente; nulo o no posterior a {@code now} ⇒ {@link #NONE}
     */
    public static UpgradeCredit of(long currentPeriodPriceCents, int currentPeriodDays, Instant nextBilling, long newPeriodPriceCents,
                                   int newPeriodDays, Instant now) {
        if (nextBilling == null || !nextBilling.isAfter(now) || currentPeriodPriceCents <= 0 || currentPeriodDays <= 0
                || newPeriodPriceCents <= 0 || newPeriodDays <= 0) return NONE;
        long remaining = Duration.between(now, nextBilling).toSeconds();
        // crédito = precio × segundos restantes / segundos del periodo, al centavo más cercano (BigInteger: precio × segundos puede desbordar long)
        BigInteger num = BigInteger.valueOf(currentPeriodPriceCents).multiply(BigInteger.valueOf(remaining));
        BigInteger den = BigInteger.valueOf(currentPeriodDays).multiply(BigInteger.valueOf(SECONDS_PER_DAY));
        long credit = num.shiftLeft(1).add(den).divide(den.shiftLeft(1)).longValueExact();
        if (credit <= 0) return NONE;
        long days = BigInteger.valueOf(credit).multiply(BigInteger.valueOf(newPeriodDays)).divide(BigInteger.valueOf(newPeriodPriceCents)).longValueExact();
        return new UpgradeCredit(credit, days);
    }
}
