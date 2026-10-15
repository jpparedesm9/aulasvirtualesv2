package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Reloj del calendario para el recordatorio y el estado de los eventos. Es un bean propio del módulo (y no un {@link Clock}
 * global) para que las pruebas lo fijen sin alterar otros componentes.
 */
@Component
public class CalendarClock {

    private final Clock clock = Clock.systemUTC();

    public Instant now() { return clock.instant(); }
}
