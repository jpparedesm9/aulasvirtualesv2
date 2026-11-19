package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisos de membresías (aviso persistido + correo derivado, ADR-0037). Se llama siempre fuera de la transacción de escritura (tras el
 * commit). Parámetros: {0} institución, {1} fecha, {2} importe, {3} miembro, {4} motivo de la baja. Un aviso nunca rompe un cobro: los
 * fallos se registran.
 */
@Component
public class MembershipNotifier {

    private static final Logger log = LoggerFactory.getLogger(MembershipNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    static final String MEMBER_LINK = "/profile/membership";
    static final String ADMIN_LINK = "/admin/income";
    /** Destinatarios por publicación del aviso de institución suspendida (el tope de correos por publicación es 1500). */
    static final int TENANT_SUSPENSION_BATCH = 500;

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

    public void welcome(MemberSub s) { toMember(s, MembershipNotificationTypes.WELCOME, () -> day(s.currentPeriodEnd())); }
    /** Fecha: hasta cuándo conserva el acceso (fin del periodo más la gracia). La gracia se lee dentro del envío: nunca lanza. */
    public void paymentFailed(MemberSub s) {
        toMember(s, MembershipNotificationTypes.PAYMENT_FAILED,
                () -> day(s.currentPeriodEnd() == null ? null : s.currentPeriodEnd().plus(Duration.ofDays(terms.graceDays()))));
    }
    /**
     * «Termina el…». El texto de {@link MembershipNotificationTypes#EXPIRING} dice que la renovación ya se canceló (PayPal solo lo envía
     * así, y una prepago cancelada que conserva el acceso hasta el fin). Una prepago de PagoPlux SIN baja pedida no se renueva sola y nadie
     * la canceló: recibe {@link MembershipNotificationTypes#PREPAID_EXPIRING}, que la invita a renovarla desde «Mi membresía». El tipo se
     * decide con la fila ya releída bajo su bloqueo, así que una baja que llegue justo antes no recibe el recordatorio.
     */
    public void expiring(MemberSub s) {
        boolean renewalReminder = s != null && s.source() == MemberSource.PAGOPLUX && !MemberSubscriptionService.cancelRequested(s);
        toMember(s, renewalReminder ? MembershipNotificationTypes.PREPAID_EXPIRING : MembershipNotificationTypes.EXPIRING, () -> day(s.currentPeriodEnd()));
    }
    public void expired(MemberSub s) { toMember(s, MembershipNotificationTypes.EXPIRED, () -> day(Instant.now())); }
    public void cancelled(MemberSub s) { toMember(s, MembershipNotificationTypes.CANCELLED, () -> day(s.currentPeriodEnd())); }
    /** Al miembro: mantuvo su membresía (spec §4.3, sucesora aprobada). Fecha: el primer cobro de la sucesora; importe: su precio. */
    public void kept(MemberSub s) {
        send(s == null ? null : s.tenantId(), MembershipNotificationTypes.KEPT, () -> List.of(s.userId()), () -> day(s.currentPeriodStart()),
                s == null ? "" : money(s.priceCents()), () -> "", null, MEMBER_LINK);
    }
    /**
     * Al miembro: la institución canceló su membresía (spec §4.4). Fecha: hasta cuándo conserva el acceso (hoy si se le reembolsó o
     * ya no está vigente); importe: lo reembolsado ({@code USD 0.00} sin reembolso).
     */
    public void cancelledByAdmin(MemberSub s, long refundedCents) {
        send(s == null ? null : s.tenantId(), MembershipNotificationTypes.CANCELLED_BY_ADMIN, () -> List.of(s.userId()),
                () -> day(refundedCents == 0 && s.status().open() && s.currentPeriodEnd() != null ? s.currentPeriodEnd() : Instant.now()),
                money(refundedCents), () -> "", null, MEMBER_LINK);
    }
    /** Al miembro: su cuenta se suspendió y su suscripción se canceló, sin más cobros. Fecha: hasta cuándo conserva el pago hecho (el fin del periodo). */
    public void cancelledBySuspension(MemberSub s) { toMember(s, MembershipNotificationTypes.CANCELLED_BY_SUSPENSION, () -> day(s.currentPeriodEnd())); }
    /**
     * A cada miembro indicado: la institución está suspendida y su suscripción se canceló, sin más cobros (spec §4.5). Un solo aviso
     * por tanda de {@link #TENANT_SUSPENSION_BATCH} destinatarios (una publicación, una transacción): con mil miembros no son mil
     * transacciones, y cada tanda queda por debajo del tope de correos por publicación. Los correos se encolan tras cada commit.
     */
    public void cancelledByTenantSuspension(UUID tenantId, List<UUID> userIds) {
        for (int from = 0; from < userIds.size(); from += TENANT_SUSPENSION_BATCH) {
            List<UUID> batch = List.copyOf(userIds.subList(from, Math.min(userIds.size(), from + TENANT_SUSPENSION_BATCH)));
            send(tenantId, MembershipNotificationTypes.CANCELLED_BY_TENANT_SUSPENSION, () -> batch, () -> day(Instant.now()), "", () -> "", null, MEMBER_LINK);
        }
    }
    public void memberJoined(MemberSub s) { toAdmins(s == null ? null : s.tenantId(), MembershipNotificationTypes.MEMBER_JOINED, "", () -> memberName(s)); }
    public void memberLeft(MemberSub s) { toAdmins(s == null ? null : s.tenantId(), MembershipNotificationTypes.MEMBER_LEFT, "", () -> memberName(s)); }
    /** A los administradores: un miembro pidió la baja. Fecha: fin del acceso (hoy si venció en el acto); motivo: código y texto tal cual (o «—»). */
    public void memberCancelled(MemberSub s, CancelReason reason) {
        send(s == null ? null : s.tenantId(), MembershipNotificationTypes.MEMBER_CANCELLED, () -> permissions.usersWithRole("admin"),
                () -> day(s.status().open() && s.currentPeriodEnd() != null ? s.currentPeriodEnd() : Instant.now()), "", () -> memberName(s),
                () -> reason(reason), ADMIN_LINK);
    }
    public void refund(UUID tenantId, long amountCents) { toAdmins(tenantId, MembershipNotificationTypes.REFUND, money(amountCents), () -> ""); }

    private void toMember(MemberSub s, String type, Supplier<String> date) {
        send(s == null ? null : s.tenantId(), type, () -> List.of(s.userId()), date, "", () -> "", null, MEMBER_LINK);
    }

    private void toAdmins(UUID tenantId, String type, String amount, Supplier<String> member) {
        send(tenantId, type, () -> permissions.usersWithRole("admin"), () -> day(Instant.now()), amount, member, null, ADMIN_LINK);
    }

    /**
     * Todo lo que puede fallar (destinatarios, fecha, nombre, institución, publicación) se evalúa dentro del try: un aviso nunca lanza.
     * Con {@code reason} nulo el aviso no lleva el parámetro {4}.
     */
    private void send(UUID tenantId, String type, Supplier<Collection<UUID>> recipients, Supplier<String> date, String amount, Supplier<String> member,
                      Supplier<String> reason, String link) {
        try {
            if (tenantId == null) throw new IllegalArgumentException("tenantId");
            TenantContext.runAs(tenantId, () -> {
                Collection<UUID> to = recipients.get();
                if (to.isEmpty()) return;
                String institution = tenants.byId(tenantId).map(TenantInfo::name).orElse("—");
                List<String> params = new ArrayList<>(List.of(NotificationRequest.clampParam(institution), date.get(), amount,
                        NotificationRequest.clampParam(member.get())));
                if (reason != null) params.add(NotificationRequest.clampParam(reason.get()));
                notifications.publish(new NotificationRequest(type, to, null, null, params, link));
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

    private static String reason(CancelReason r) {
        if (r == null || (r.code() == null && r.text() == null)) return "—";
        if (r.text() == null) return r.code();
        return r.code() == null ? r.text() : r.code() + ": " + r.text();
    }

    private static String day(Instant i) { return i == null ? "—" : DAY.format(i); }

    static String money(long cents) { return String.format(Locale.ROOT, "USD %d.%02d", cents / 100, Math.abs(cents % 100)); }
}
