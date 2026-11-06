package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.CouponStore.Coupon;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Correo de invitación con un cupón (ADR-0102): código, plan, duración, fecha límite de canje y un botón al registro público con el código
 * precargado ({@code https://<dominio base>/register?cupon=...}). Va por el carril transaccional de {@link EmailSender}; el lote está
 * acotado a 200 destinatarios por petición.
 */
@Component
public class CouponInvitationMailer {

    private static final String BRAND = "Aulas Virtuales";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final EmailSender email;
    private final Messages messages;
    private final TenancyProperties tenancy;

    CouponInvitationMailer(EmailSender email, Messages messages, TenancyProperties tenancy) {
        this.email = email;
        this.messages = messages;
        this.tenancy = tenancy;
    }

    public String registerUrl(String code) {
        return "https://" + tenancy.baseDomain() + "/register?cupon=" + URLEncoder.encode(code, StandardCharsets.UTF_8);
    }

    public void send(Coupon c, Plan plan, String message, Locale locale) {
        String duration = duration(c, locale);
        EmailLayout layout = EmailLayout.of(BRAND).lang(locale.toLanguageTag())
                .preheader(messages.get(locale, "mail.coupon-invite.preheader", plan.name(), duration))
                .heading(messages.get(locale, "mail.coupon-invite.heading"))
                .text(message == null || message.isBlank() ? messages.get(locale, "mail.coupon-invite.body", plan.name(), duration) : message.strip())
                .detail(messages.get(locale, "mail.coupon-invite.code"), c.code())
                .detail(messages.get(locale, "mail.coupon-invite.plan"), plan.name())
                .detail(messages.get(locale, "mail.coupon-invite.duration"), duration);
        if (c.expiresAt() != null) layout.detail(messages.get(locale, "mail.coupon-invite.redeem-by"), DAY.format(c.expiresAt()));
        layout.action(messages.get(locale, "mail.coupon-invite.action"), registerUrl(c.code()), messages.get(locale, "mail.layout.fallback"))
                .note(messages.get(locale, "mail.coupon-invite.note"))
                .footer(messages.get(locale, "mail.coupon-invite.footer"));
        email.send(layout.build(c.recipientEmail(), messages.get(locale, "mail.coupon-invite.subject")));
    }

    String duration(Coupon c, Locale locale) {
        if (c.grantDays() != null) return messages.get(locale, "mail.coupon-invite.days", c.grantDays());
        return messages.get(locale, c.period() == SubscriptionPeriod.ANNUAL ? "mail.coupon-invite.year" : "mail.coupon-invite.month");
    }
}
