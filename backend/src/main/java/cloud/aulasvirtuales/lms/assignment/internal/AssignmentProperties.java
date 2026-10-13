package cloud.aulasvirtuales.lms.assignment.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades de las tareas ({@code app.assignment}). El tope de bytes de las entregas vive en el almacenamiento
 * ({@code app.storage.assignment.max-upload-bytes}).
 *
 * @param tick                intervalo entre pasadas del recordatorio de plazo
 * @param initialDelay        espera antes de la primera pasada tras el arranque
 * @param reminderLead        antelación a {@code due_at} con la que se avisa a quien aún no entregó
 * @param cleanupDelay        intervalo entre barridos de subidas abandonadas
 * @param cleanupInitialDelay espera antes del primer barrido tras el arranque
 */
@ConfigurationProperties("app.assignment")
public record AssignmentProperties(@DefaultValue("PT15M") Duration tick,
                                   @DefaultValue("PT1M") Duration initialDelay,
                                   @DefaultValue("PT24H") Duration reminderLead,
                                   @DefaultValue("PT24H") Duration cleanupDelay,
                                   @DefaultValue("PT10M") Duration cleanupInitialDelay) {

    public AssignmentProperties {
        requirePositive("tick", tick);
        requirePositive("initial-delay", initialDelay);
        requirePositive("reminder-lead", reminderLead);
        requirePositive("cleanup-delay", cleanupDelay);
        requirePositive("cleanup-initial-delay", cleanupInitialDelay);
    }

    private static void requirePositive(String name, Duration value) {
        if (value.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException("app.assignment." + name + " debe ser mayor que cero");
    }
}
