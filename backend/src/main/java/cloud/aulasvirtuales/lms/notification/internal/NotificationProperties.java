package cloud.aulasvirtuales.lms.notification.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades de los avisos.
 *
 * @param retention          antigüedad a partir de la cual se borran los avisos
 * @param maxEmailPerPublish tope de correos inmediatos por publicación; el resto queda solo en la campana
 * @param unreadCap          tope del contador de no leídos (más allá se muestra «N+»)
 * @param cleanupDelay       intervalo entre limpiezas de retención
 * @param cleanupInitialDelay espera antes de la primera limpieza tras el arranque
 */
@ConfigurationProperties("app.notifications")
public record NotificationProperties(@DefaultValue("90d") Duration retention,
                                     @DefaultValue("1500") int maxEmailPerPublish,
                                     @DefaultValue("20") int defaultPageSize,
                                     @DefaultValue("50") int maxPageSize,
                                     @DefaultValue("100") int unreadCap,
                                     @DefaultValue("PT24H") Duration cleanupDelay,
                                     @DefaultValue("PT10M") Duration cleanupInitialDelay) {

    public NotificationProperties {
        requirePositive("retention", retention);
        requireAtLeastOne("max-email-per-publish", maxEmailPerPublish);
        requireAtLeastOne("default-page-size", defaultPageSize);
        requireAtLeastOne("max-page-size", maxPageSize);
        requireAtLeastOne("unread-cap", unreadCap);
        requirePositive("cleanup-delay", cleanupDelay);
        requirePositive("cleanup-initial-delay", cleanupInitialDelay);
        if (defaultPageSize > maxPageSize) {
            throw new IllegalArgumentException("app.notifications.default-page-size no puede superar max-page-size");
        }
    }

    private static void requirePositive(String name, Duration value) {
        if (value.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException("app.notifications." + name + " debe ser mayor que cero");
    }

    private static void requireAtLeastOne(String name, int value) {
        if (value < 1) throw new IllegalArgumentException("app.notifications." + name + " debe ser al menos 1");
    }
}
