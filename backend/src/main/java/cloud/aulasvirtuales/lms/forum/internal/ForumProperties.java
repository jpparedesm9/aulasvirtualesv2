package cloud.aulasvirtuales.lms.forum.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades del foro. El tope de bytes de los adjuntos vive en el almacenamiento ({@code app.storage.forum.max-attachment-bytes}).
 *
 * @param editWindow          ventana tras publicar en la que el autor puede editar o borrar su aportación
 * @param reportRetention     antigüedad a partir de la cual se borran los reportes resueltos
 * @param cleanupDelay        intervalo entre limpiezas periódicas
 * @param cleanupInitialDelay espera antes de la primera limpieza tras el arranque
 * @param activityTick        intervalo entre pasadas de los avisos de plazo y cierre de las actividades
 * @param activityInitialDelay espera antes de la primera pasada de avisos tras el arranque
 * @param reminderLead        antelación a {@code due_at} con la que se avisa a quien aún no participó
 * @param defaultPageSize     tamaño de página por defecto
 * @param maxPageSize         tamaño de página máximo
 */
@ConfigurationProperties("app.forum")
public record ForumProperties(@DefaultValue("PT15M") Duration editWindow,
                              @DefaultValue("P90D") Duration reportRetention,
                              @DefaultValue("PT24H") Duration cleanupDelay,
                              @DefaultValue("PT10M") Duration cleanupInitialDelay,
                              @DefaultValue("PT15M") Duration activityTick,
                              @DefaultValue("PT1M") Duration activityInitialDelay,
                              @DefaultValue("PT24H") Duration reminderLead,
                              @DefaultValue("20") int defaultPageSize,
                              @DefaultValue("50") int maxPageSize) {

    public ForumProperties {
        requirePositive("edit-window", editWindow);
        requirePositive("report-retention", reportRetention);
        requirePositive("cleanup-delay", cleanupDelay);
        requirePositive("cleanup-initial-delay", cleanupInitialDelay);
        requirePositive("activity-tick", activityTick);
        requirePositive("activity-initial-delay", activityInitialDelay);
        requirePositive("reminder-lead", reminderLead);
        requireAtLeastOne("default-page-size", defaultPageSize);
        requireAtLeastOne("max-page-size", maxPageSize);
        if (defaultPageSize > maxPageSize) {
            throw new IllegalArgumentException("app.forum.default-page-size no puede superar max-page-size");
        }
    }

    private static void requirePositive(String name, Duration value) {
        if (value.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException("app.forum." + name + " debe ser mayor que cero");
    }

    private static void requireAtLeastOne(String name, int value) {
        if (value < 1) throw new IllegalArgumentException("app.forum." + name + " debe ser al menos 1");
    }
}
