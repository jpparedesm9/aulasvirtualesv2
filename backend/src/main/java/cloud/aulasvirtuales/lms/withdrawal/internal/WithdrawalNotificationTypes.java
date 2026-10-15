package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** Avisos de retiros a la institución: campana y correo, obligatorios (spec C §7). */
@Component
class WithdrawalNotificationTypes implements NotificationTypes {

    static final String REQUESTED = "withdrawal.requested";
    static final String APPROVED = "withdrawal.approved";
    static final String PAID = "withdrawal.paid";
    static final String REJECTED = "withdrawal.rejected";

    @Override
    public List<NotificationType> types() {
        return Stream.of(REQUESTED, APPROVED, PAID, REJECTED).map(code -> new NotificationType(code, NotificationMode.ALL, true)).toList();
    }
}
