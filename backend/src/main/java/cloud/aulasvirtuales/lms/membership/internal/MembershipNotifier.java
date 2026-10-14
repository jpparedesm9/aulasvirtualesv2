package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisos de membresías (aviso persistido + correo derivado, ADR-0037). Se llama siempre fuera de la transacción de escritura (tras el
 * commit). Parámetros: {0} institución, {1} fecha, {2} importe, {3} miembro. Un aviso nunca rompe un cobro: los fallos se registran.
 */
@Component
public class MembershipNotifier {

    private static final Logger log = LoggerFactory.getLogger(MembershipNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    static final String MEMBER_LINK = "/profile/membership";
    static final String ADMIN_LINK = "/admin/income";

    private final Notifications notifications;
    private final Permissions permissions;
    private final TenantLookup tenants;
    private final UserAccounts accounts;
    private final BillingTerms terms;

    MembershipNotifier(Notifications notifications, Permissions permissions, TenantLookup tenants, UserAccounts accounts, BillingTerms terms) {
        this.notifications = notifications;
        this.permissions = permissions;
        this.tenants = tenants;
        this.accounts = accounts;
        this.terms = terms;
    }

    public void welcome(MemberSub s) { toMember(s, MembershipNotificationTypes.WELCOME, day(s.currentPeriodEnd())); }
    /** Fecha: hasta cuándo conserva el acceso (fin del periodo más la gracia). */
    public void paymentFailed(MemberSub s) {
        toMember(s, MembershipNotificationTypes.PAYMENT_FAILED, day(s.currentPeriodEnd() == null ? null : s.currentPeriodEnd().plus(Duration.ofDays(terms.graceDays()))));
    }
    public void expiring(MemberSub s) { toMember(s, MembershipNotificationTypes.EXPIRING, day(s.currentPeriodEnd())); }
    public void expired(MemberSub s) { toMember(s, MembershipNotificationTypes.EXPIRED, day(Instant.now())); }
    public void cancelled(MemberSub s) { toMember(s, MembershipNotificationTypes.CANCELLED, day(s.currentPeriodEnd())); }
    public void memberJoined(MemberSub s) { toAdmins(s.tenantId(), MembershipNotificationTypes.MEMBER_JOINED, day(Instant.now()), "", memberName(s)); }
    public void memberLeft(MemberSub s) { toAdmins(s.tenantId(), MembershipNotificationTypes.MEMBER_LEFT, day(Instant.now()), "", memberName(s)); }
    public void refund(UUID tenantId, long amountCents) { toAdmins(tenantId, MembershipNotificationTypes.REFUND, day(Instant.now()), money(amountCents), ""); }

    private void toMember(MemberSub s, String type, String date) {
        send(s.tenantId(), type, () -> List.of(s.userId()), date, "", "", MEMBER_LINK);
    }

    private void toAdmins(UUID tenantId, String type, String date, String amount, String member) {
        send(tenantId, type, () -> permissions.usersWithRole("admin"), date, amount, member, ADMIN_LINK);
    }

    private void send(UUID tenantId, String type, java.util.function.Supplier<Collection<UUID>> recipients, String date, String amount, String member, String link) {
        try {
            TenantContext.runAs(tenantId, () -> {
                Collection<UUID> to = recipients.get();
                if (to.isEmpty()) return;
                String institution = tenants.byId(tenantId).map(TenantInfo::name).orElse("—");
                notifications.publish(new NotificationRequest(type, to, null, null,
                        List.of(NotificationRequest.clampParam(institution), date, amount, NotificationRequest.clampParam(member)), link));
            });
        } catch (RuntimeException e) {
            log.warn("Aviso de membresía {} no enviado para la institución {} ({})", type, tenantId, e.getClass().getSimpleName());
        }
    }

    private String memberName(MemberSub s) {
        try {
            return TenantContext.runAs(s.tenantId(), () -> accounts.findById(s.userId()).map(UserAccount::displayName).orElse("—"));
        } catch (RuntimeException e) {
            return "—";
        }
    }

    private static String day(Instant i) { return i == null ? "—" : DAY.format(i); }

    static String money(long cents) { return String.format(Locale.ROOT, "USD %d.%02d", cents / 100, Math.abs(cents % 100)); }
}
