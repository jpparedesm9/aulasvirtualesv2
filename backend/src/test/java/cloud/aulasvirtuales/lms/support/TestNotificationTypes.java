package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Tipos de aviso solo para tests. No tienen textos ({@code Messages} devuelve la clave): las aserciones de idioma y enlace
 * usan {@code system.test}. No crear un {@code messages.properties} de test, taparía el de producción.
 */
@Component
public class TestNotificationTypes implements NotificationTypes {

    public static final String ALL = "test.all";
    public static final String BELL = "test.bell";
    public static final String MUST = "test.must";

    @Override
    public List<NotificationType> types() {
        return List.of(new NotificationType(ALL, NotificationMode.ALL, false),
                new NotificationType(BELL, NotificationMode.IN_APP, false),
                new NotificationType(MUST, NotificationMode.ALL, true));
    }
}
