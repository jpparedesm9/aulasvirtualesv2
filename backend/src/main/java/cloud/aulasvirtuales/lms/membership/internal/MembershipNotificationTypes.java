package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Avisos de membresías (spec B §6, R16): al miembro, obligatorios; a los administradores, altas, bajas pedidas y bajas silenciables y reembolsos obligatorios. */
@Component
class MembershipNotificationTypes implements NotificationTypes {

    static final String WELCOME = "membership.welcome";
    static final String PAYMENT_FAILED = "membership.payment-failed";
    static final String EXPIRING = "membership.expiring";
    /** Recordatorio de renovación de una prepago de PagoPlux sin baja pedida: no se renueva sola, así que invita a renovarla (EXPIRING dice que ya se canceló). */
    static final String PREPAID_EXPIRING = "membership.prepaid-expiring";
    static final String EXPIRED = "membership.expired";
    static final String CANCELLED = "membership.cancelled";
    static final String KEPT = "membership.kept";
    static final String CANCELLED_BY_ADMIN = "membership.cancelled-by-admin";
    static final String CANCELLED_BY_SUSPENSION = "membership.cancelled-by-suspension";
    static final String CANCELLED_BY_TENANT_SUSPENSION = "membership.cancelled-by-tenant-suspension";
    static final String MEMBER_JOINED = "membership.member-joined";
    static final String MEMBER_LEFT = "membership.member-left";
    static final String MEMBER_CANCELLED = "membership.member-cancelled";
    static final String REFUND = "membership.refund";

    @Override
    public List<NotificationType> types() {
        return List.of(
                new NotificationType(WELCOME, NotificationMode.ALL, true),
                new NotificationType(PAYMENT_FAILED, NotificationMode.ALL, true),
                new NotificationType(EXPIRING, NotificationMode.ALL, true),
                new NotificationType(PREPAID_EXPIRING, NotificationMode.ALL, true),
                new NotificationType(EXPIRED, NotificationMode.ALL, true),
                new NotificationType(CANCELLED, NotificationMode.ALL, true),
                new NotificationType(KEPT, NotificationMode.ALL, true),
                new NotificationType(CANCELLED_BY_ADMIN, NotificationMode.ALL, true),
                new NotificationType(CANCELLED_BY_SUSPENSION, NotificationMode.ALL, true, true),
                new NotificationType(CANCELLED_BY_TENANT_SUSPENSION, NotificationMode.ALL, true),
                new NotificationType(MEMBER_JOINED, NotificationMode.ALL, false),
                new NotificationType(MEMBER_LEFT, NotificationMode.ALL, false),
                new NotificationType(MEMBER_CANCELLED, NotificationMode.ALL, false),
                new NotificationType(REFUND, NotificationMode.ALL, true));
    }
}
