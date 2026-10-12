package cloud.aulasvirtuales.lms.forum.internal;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Reloj del foro para las reglas que dependen de la hora (estado de una actividad: {@code UPCOMING/OPEN/OVERDUE/CLOSED}). Es un
 * bean propio del módulo (y no un {@link Clock} global) para que las pruebas lo fijen sin alterar otros componentes.
 */
@Component
public class ForumClock {

    private final Clock clock = Clock.systemUTC();

    public Instant now() { return clock.instant(); }
}
