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
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private final PasswordResetTokenRepository tokens;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final EmailSender email;
    private final Messages messages;
    private final AuthProperties props;
    private final TokenService tokenService;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService(PasswordResetTokenRepository tokens, UserAccounts accounts, TenantLookup tenants,
                                EmailSender email, Messages messages, AuthProperties props, TokenService tokenService) {
        this.tokens = tokens;
        this.accounts = accounts;
        this.tenants = tenants;
        this.email = email;
        this.messages = messages;
        this.props = props;
        this.tokenService = tokenService;
    }

    /**
     * Siempre silencioso: no revela si la cuenta existe ni si el correo pudo enviarse. El correo se envía tras el
     * commit (no se retiene la conexión durante SMTP y un commit fallido nunca envía un token muerto).
     */
    @Transactional
    public void request(String emailAddress) {
        accounts.findByLogin(emailAddress).filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE).ifPresent(user -> {
            byte[] b = new byte[32];
            random.nextBytes(b);
            String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
            Instant now = Instant.now();
            tokens.invalidateOutstanding(user.id(), now);
            tokens.save(new PasswordResetToken(user.id(), TokenService.hash(raw), now.plus(Duration.ofHours(1))));
            TenantInfo t = tenants.require();
            String link = "https://" + t.primaryHostname() + props.resetPath() + "?token=" + raw;
            Locale locale = LocaleContextHolder.getLocale();
            EmailMessage message = new EmailMessage(user.email(),
                    messages.get(locale, "mail.password-reset.subject", t.name()),
                    messages.get(locale, "mail.password-reset.body", user.displayName(), link));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        email.send(message);
                    } catch (RuntimeException e) {
                        // best-effort: un fallo de correo no debe distinguir cuentas existentes de inexistentes
                        log.warn("No se pudo enviar el correo de recuperación (usuario {}): {}", user.id(), e.toString());
                    }
                }
            });
        });
    }

    /**
     * Consume el token de forma atómica y cambia la contraseña en la misma transacción: si la política rechaza la
     * contraseña (PASSWORD_POLICY) el consumo se revierte y el token sigue siendo utilizable. Devuelve el usuario para
     * que el llamador limpie el bloqueo por intentos fallidos una vez confirmada la transacción.
     */
    @Transactional
    public UUID confirm(String rawToken, String newPassword) {
        Instant now = Instant.now();
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        if (tokens.consume(token.getId(), now) != 1) throw new DomainException(ErrorCode.TOKEN_INVALID);
        accounts.changePassword(token.getUserId(), newPassword);
        tokenService.revokeAllForUser(token.getUserId());
        return token.getUserId();
    }
}
