package cloud.aulasvirtuales.lms.notification;

/** Punto de entrada para que otros módulos avisen a los usuarios. */
public interface Notifications {

    void publish(NotificationRequest request);
}
