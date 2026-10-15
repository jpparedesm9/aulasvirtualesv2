package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** `app.calendar.*`: cadencia del recordatorio y su antelación (24 h, como Skool). */
@ConfigurationProperties("app.calendar")
public record CalendarProperties(@DefaultValue("PT15M") Duration tick,
                                 @DefaultValue("PT1M") Duration initialDelay,
                                 @DefaultValue("PT24H") Duration reminderLead) {
    public CalendarProperties {
        if (tick.isNegative() || tick.isZero()) throw new IllegalArgumentException("app.calendar.tick debe ser positivo");
        if (initialDelay.isNegative()) throw new IllegalArgumentException("app.calendar.initial-delay no puede ser negativo");
        if (reminderLead.isNegative() || reminderLead.isZero()) throw new IllegalArgumentException("app.calendar.reminder-lead debe ser positivo");
    }
}
