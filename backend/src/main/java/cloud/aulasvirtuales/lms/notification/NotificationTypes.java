package cloud.aulasvirtuales.lms.notification;

import java.util.List;

/**
 * Interface: NotificationTypes
 *
 * Los módulos productores aportan un {@code @Component} que implementa esta interfaz con sus tipos de aviso. El módulo de
 * notificaciones los recoge todos; un código repetido hace fallar el arranque.
 */
public interface NotificationTypes {

    List<NotificationType> types();
}
