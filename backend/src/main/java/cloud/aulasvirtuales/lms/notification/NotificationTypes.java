package cloud.aulasvirtuales.lms.notification;

import java.util.List;

/**
 * Interface: NotificationTypes
 *
 * Producer modules contribute a {@code @Component} that implements this interface with their notice types. The
 * notifications module collects them all; a repeated code makes startup fail.
 */
public interface NotificationTypes {

    List<NotificationType> types();
}
