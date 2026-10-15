package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisa a quien pidió el retiro y a los administradores (rol {@code admin}) y, en solicitudes nuevas, escribe al contacto de cobros
 * de la plataforma ({@code billing.contact_email}). Se llama siempre después del commit; un fallo se registra (solo la clase) y se
 * descarta: nunca lanza ni deshace la operación de dinero. Nunca lleva el destino: solo importes, fecha, referencia o motivo y las horas de proceso ({4}).
 */
@Component
public class WithdrawalNotifier {

    private static final Logger log = LoggerFactory.getLogger(WithdrawalNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final String LINK = "/admin/withdrawals";
    private static final Locale PLATFORM_LOCALE = Locale.forLanguageTag("es");

    private final Notifications notifications;
    private final Permissions permissions;
    private final TenantLookup tenants;
    private final EmailSender email;
    private final Messages messages;
    private final WithdrawalSettings settings;

    WithdrawalNotifier(Notifications notifications, Permissions permissions, TenantLookup tenants, EmailSender email, Messages messages,
                       WithdrawalSettings settings) {
        this.notifications = notifications;
        this.permissions = permissions;
        this.tenants = tenants;
        this.email = email;
        this.messages = messages;
        this.settings = settings;
    }

    public void requested(Withdrawal w) {
        notifyTenant(w, WithdrawalNotificationTypes.REQUESTED, "");
        notifyPlatform(w);
    }

    public void approved(Withdrawal w) { notifyTenant(w, WithdrawalNotificationTypes.APPROVED, ""); }

    public void paid(Withdrawal w) { notifyTenant(w, WithdrawalNotificationTypes.PAID, w == null ? null : w.paidReference()); }

    public void rejected(Withdrawal w) { notifyTenant(w, WithdrawalNotificationTypes.REJECTED, w == null ? null : w.rejectReason()); }

    /** Todo lo que puede fallar (destinatarios, importes, publicación) va dentro del try: un aviso nunca lanza. */
    private void notifyTenant(Withdrawal w, String type, String extra) {
        try {
            TenantContext.runAs(w.tenantId(), () -> {
                LinkedHashSet<UUID> to = new LinkedHashSet<>();
                to.add(w.requestedBy());
                to.addAll(permissions.usersWithRole("admin"));
                notifications.publish(new NotificationRequest(type, to, null, null,
                        List.of(Money.usd(w.grossCents()), Money.usd(w.netCents()), DAY.format(Instant.now()),
                                NotificationRequest.clampParam(extra == null ? "" : extra), String.valueOf(WithdrawalService.PROCESSING_HOURS)), LINK));
            });
        } catch (RuntimeException e) {
            log.warn("Aviso de retiro {} no enviado para la institución {} ({})", type, w == null ? null : w.tenantId(), e.getClass().getSimpleName());
        }
    }

    private void notifyPlatform(Withdrawal w) {
        try {
            String to = settings.current().contactEmail();
            if (to == null || to.isBlank()) return;
            String slug = tenants.byId(w.tenantId()).map(TenantInfo::slug).orElse(w.tenantId().toString());
            String gross = Money.usd(w.grossCents());
            email.send(EmailLayout.of("Aulas Virtuales").lang("es")
                    .preheader(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.preheader", slug))
                    .heading(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.heading"))
                    .text(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.body", slug, gross, Money.usd(w.netCents()), WithdrawalService.PROCESSING_HOURS))
                    .detail(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.method"),
                            messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.method." + w.method().name().toLowerCase(Locale.ROOT)))
                    .footer(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.footer"))
                    .build(to, messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.subject", slug, gross)));
        } catch (RuntimeException e) {
            log.warn("Correo de solicitud de retiro no enviado al contacto de la plataforma ({})", e.getClass().getSimpleName());
        }
    }
}
