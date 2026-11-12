package cloud.aulasvirtuales.lms.certificate.internal;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Reloj del certificado: decide qué ítems están vivos y qué tareas vencieron al evaluar. Bean propio del módulo (y no un {@link Clock}
 * global) para que las pruebas lo fijen sin alterar otros componentes.
 */
@Component
class CertificateClock {

    private final Clock clock = Clock.systemUTC();

    Instant now() { return clock.instant(); }
}
