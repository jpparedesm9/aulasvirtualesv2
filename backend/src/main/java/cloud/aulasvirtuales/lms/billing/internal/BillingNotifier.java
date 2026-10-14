package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisa a los administradores de la institución (rol {@code admin}; spec §10). Parámetros: {0} plan, {1} fecha, {2} importe.
 * Enlace: {@code /admin/billing}. Un aviso nunca rompe un cobro: cualquier fallo se registra y se descarta.
 */
@Component
public class BillingNotifier {

    private static final Logger log = LoggerFactory.getLogger(BillingNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final Notifications notifications;
    private final Permissions permissions;
    private final BillingPlanStore plans;

    BillingNotifier(Notifications notifications, Permissions permissions, BillingPlanStore plans) {
        this.notifications = notifications;
        this.permissions = permissions;
        this.plans = plans;
    }

    public void activated(Sub s) { send(s, BillingNotificationTypes.ACTIVATED, day(s.currentPeriodEnd()), ""); }
    public void paymentReceived(Sub s, int amountCents) { send(s, BillingNotificationTypes.PAYMENT_RECEIVED, day(Instant.now()), money(amountCents)); }
    public void paymentFailed(Sub s) { send(s, BillingNotificationTypes.PAYMENT_FAILED, day(s.currentPeriodEnd()), ""); }
    public void expiring(Sub s) { send(s, BillingNotificationTypes.EXPIRING, day(s.currentPeriodEnd()), ""); }
    public void expired(Sub s) { send(s, BillingNotificationTypes.EXPIRED, day(Instant.now()), ""); }
    public void cancelled(Sub s) { send(s, BillingNotificationTypes.CANCELLED, day(s.currentPeriodEnd()), ""); }

    private void send(Sub s, String type, String date, String amount) {
        try {
            TenantContext.runAs(s.tenantId(), () -> {
                List<UUID> admins = permissions.usersWithRole("admin");
                if (admins.isEmpty()) return;
                notifications.publish(new NotificationRequest(type, admins, null, null,
                        List.of(NotificationRequest.clampParam(planName(s)), date, amount), "/admin/billing"));
            });
        } catch (RuntimeException e) {
            log.warn("Aviso de cobros {} no enviado para la institución {} ({})", type, s.tenantId(), e.getClass().getSimpleName());
        }
    }

    private String planName(Sub s) { return plans.byId(s.planId()).map(BillingPlanStore.Plan::name).orElse("—"); }

    private static String day(Instant i) { return i == null ? "—" : DAY.format(i); }

    private static String money(int cents) { return String.format(Locale.ROOT, "USD %d.%02d", cents / 100, cents % 100); }
}
