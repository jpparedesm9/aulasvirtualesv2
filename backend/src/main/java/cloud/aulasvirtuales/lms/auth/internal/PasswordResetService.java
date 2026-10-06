package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.domain.PasswordResetToken;
import cloud.aulasvirtuales.lms.auth.internal.repo.PasswordResetTokenRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private final PasswordResetTokenRepository tokens;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final EmailSender email;
    private final Messages messages;
    private final AuthProperties props;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService(PasswordResetTokenRepository tokens, UserAccounts accounts, TenantLookup tenants,
                                EmailSender email, Messages messages, AuthProperties props) {
        this.tokens = tokens;
        this.accounts = accounts;
        this.tenants = tenants;
        this.email = email;
        this.messages = messages;
        this.props = props;
    }

    /** Siempre silencioso: no revela si la cuenta existe ni si el correo pudo enviarse. */
    @Transactional
    public void request(String emailAddress) {
        accounts.findByLogin(emailAddress).filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE).ifPresent(user -> {
            byte[] b = new byte[32];
            random.nextBytes(b);
            String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
            tokens.save(new PasswordResetToken(user.id(), TokenService.hash(raw), Instant.now().plus(Duration.ofHours(1))));
            TenantInfo t = tenants.require();
            String link = "https://" + t.primaryHostname() + props.resetPath() + "?token=" + raw;
            Locale locale = LocaleContextHolder.getLocale();
            try {
                email.send(new EmailMessage(user.email(),
                        messages.get(locale, "mail.password-reset.subject", t.name()),
                        messages.get(locale, "mail.password-reset.body", user.displayName(), link)));
            } catch (RuntimeException e) {
                // best-effort: un fallo de correo no debe distinguir cuentas existentes de inexistentes
                log.warn("No se pudo enviar el correo de recuperación (usuario {}): {}", user.id(), e.toString());
            }
        });
    }

    @Transactional
    public void confirm(String rawToken, String newPassword) {
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken))
                .filter(t -> t.isUsable(Instant.now()))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        accounts.changePassword(token.getUserId(), newPassword);
        token.markUsed();
    }
}
