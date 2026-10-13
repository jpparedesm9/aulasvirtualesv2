package cloud.aulasvirtuales.lms.assignment.internal;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Reloj de las tareas para las reglas que dependen de la hora (ventana de entrega, tardanza). Bean propio del módulo (y no un
 * {@link Clock} global) para que las pruebas lo fijen sin alterar otros componentes.
 */
@Component
public class AssignmentClock {

    private final Clock clock = Clock.systemUTC();

    public Instant now() { return clock.instant(); }
}
