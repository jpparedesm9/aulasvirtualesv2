package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Avisos de cobros a los administradores: campana y correo, obligatorios (una renovación fallida no se silencia). */
@Component
class BillingNotificationTypes implements NotificationTypes {

    static final String ACTIVATED = "billing.subscription-activated";
    static final String PAYMENT_RECEIVED = "billing.payment-received";
    static final String PAYMENT_FAILED = "billing.payment-failed";
    static final String EXPIRING = "billing.subscription-expiring";
    static final String EXPIRED = "billing.subscription-expired";
    static final String CANCELLED = "billing.subscription-cancelled";

    @Override
    public List<NotificationType> types() {
        return List.of(ACTIVATED, PAYMENT_RECEIVED, PAYMENT_FAILED, EXPIRING, EXPIRED, CANCELLED).stream()
                .map(code -> new NotificationType(code, NotificationMode.ALL, true)).toList();
    }
}
