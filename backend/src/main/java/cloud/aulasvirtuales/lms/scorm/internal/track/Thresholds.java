package cloud.aulasvirtuales.lms.scorm.internal.track;

import java.math.BigDecimal;

/**
 * Umbrales del manifiesto; cualquiera puede ser {@code null}.
 *
 * @param masteryScore        {@code masteryscore} (1.2), de 0 a 100 como {@code cmi.core.score.raw}
 * @param completionThreshold {@code completionThreshold} (2004), de 0 a 1
 * @param scaledPassingScore  {@code scaledPassingScore} (2004), de 0 a 1
 */
public record Thresholds(BigDecimal masteryScore, BigDecimal completionThreshold, BigDecimal scaledPassingScore) {

    public static final Thresholds NONE = new Thresholds(null, null, null);
}
