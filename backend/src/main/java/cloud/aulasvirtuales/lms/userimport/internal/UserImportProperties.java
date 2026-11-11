package cloud.aulasvirtuales.lms.userimport.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades de la carga masiva de usuarios.
 *
 * @param welcomePerTick     bienvenidas entregadas como mucho por institución y pasada (el carril masivo garantiza 500)
 * @param welcomeDelay       intervalo entre pasadas de entrega de bienvenidas
 * @param welcomeMaxAttempts intentos de entrega antes de dar una bienvenida por fallida
 * @param retention          antigüedad a partir de la cual la limpieza diaria borra lo ya terminado (y ventana de la lista de trabajos)
 * @param peoplePerTick      personas que el trabajo de carga procesa como mucho por pasada
 * @param processDelay       intervalo entre pasadas del trabajo de carga
 */
@ConfigurationProperties("app.user-import")
public record UserImportProperties(@DefaultValue("50") int welcomePerTick,
                                   @DefaultValue("PT1M") Duration welcomeDelay,
                                   @DefaultValue("5") int welcomeMaxAttempts,
                                   @DefaultValue("P30D") Duration retention,
                                   @DefaultValue("25") int peoplePerTick,
                                   @DefaultValue("PT10S") Duration processDelay) {

    public UserImportProperties {
        requireAtLeastOne("welcome-per-tick", welcomePerTick);
        requirePositive("welcome-delay", welcomeDelay);
        requireAtLeastOne("welcome-max-attempts", welcomeMaxAttempts);
        requirePositive("retention", retention);
        requireAtLeastOne("people-per-tick", peoplePerTick);
        requirePositive("process-delay", processDelay);
    }

    private static void requirePositive(String name, Duration value) {
        if (value.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException("app.user-import." + name + " debe ser mayor que cero");
    }

    private static void requireAtLeastOne(String name, int value) {
        if (value < 1) throw new IllegalArgumentException("app.user-import." + name + " debe ser al menos 1");
    }
}
