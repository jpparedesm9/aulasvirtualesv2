package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.domain.PasswordResetToken;
import cloud.aulasvirtuales.lms.auth.internal.repo.PasswordResetTokenRepository;
import cloud.aulasvirtuales.lms.identity.PreparedPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UserCreated;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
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
import org.springframework.context.event.EventListener;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Class: PasswordResetService
 *
 * Single-use links sent by email: password recovery, welcome for accounts created by an administrator, membership confirmation
 * (PENDING accounts) and the password-change notice. Only the token hash is stored in the database; issuing a link invalidates the
 * pending ones of that account. Emails go out after the commit and without propagating send failures, so that they neither distinguish
 * existing accounts from non-existing ones nor hold a connection during SMTP. Confirmation links and password links share a table but
 * are not interchangeable: confirmation requires a PENDING account and recovery an ACTIVE one.
 */
@Service
public class PasswordResetService implements cloud.aulasvirtuales.lms.auth.AccountConfirmations, cloud.aulasvirtuales.lms.auth.WelcomeMail {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private final PasswordResetTokenRepository tokens;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final EmailSender email;
    private final Messages messages;
    private final AuthProperties props;
    private final TokenService tokenService;
    private final TransactionTemplate ownTransaction;
    private final TransactionTemplate transaction;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService(PasswordResetTokenRepository tokens, UserAccounts accounts, TenantLookup tenants,
                                EmailSender email, Messages messages, AuthProperties props, TokenService tokenService,
                                PlatformTransactionManager txManager) {
        this.tokens = tokens;
        this.accounts = accounts;
        this.tenants = tenants;
        this.email = email;
        this.messages = messages;
        this.props = props;
        this.tokenService = tokenService;
        this.ownTransaction = new TransactionTemplate(txManager);
        this.transaction = new TransactionTemplate(txManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Function: request
     *
     * Sends the recovery link (valid for 1 hour) if there is an active account with that login.
     *
     * Always silent: it does not reveal whether the account exists or whether the email could be sent. The email is sent after the
     * commit (no connection is held during SMTP and a failed commit never sends a dead token).
     *
     * Parameters:
     *
     *    emailAddress - Login (email or username) typed in the form.
     */
    @Transactional
    public void request(String emailAddress) {
        accounts.findByLogin(emailAddress).filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE).ifPresent(user -> {
            TenantInfo t = tenants.require();
            String link = issueLink(user.id(), Duration.ofHours(1), t, props.resetPath());
            Locale locale = LocaleContextHolder.getLocale();
            sendAfterCommit(layout(locale, t)
                    .preheader(messages.get(locale, "mail.password-reset.preheader"))
                    .heading(messages.get(locale, "mail.password-reset.heading"))
                    .text(messages.get(locale, "mail.password-reset.body", user.displayName(), t.name()))
                    .action(messages.get(locale, "mail.password-reset.action"), link, messages.get(locale, "mail.layout.fallback"))
                    .note(messages.get(locale, "mail.password-reset.note"))
                    .build(user.email(), messages.get(locale, "mail.password-reset.subject", t.name())), "recuperación", user.id());
        });
    }

    static final String CONFIRM_PATH = "/unirse/confirmar";

    @Override
    @Transactional
    public void sendConfirmation(UUID userId, Duration ttl) {
        accounts.findById(userId).filter(u -> u.status() == UserAccount.UserStatusView.PENDING).ifPresent(user -> {
            TenantInfo t = tenants.require();
            String link = issueLink(user.id(), ttl, t, CONFIRM_PATH);
            Locale locale = Locale.forLanguageTag(user.locale() == null ? "es" : user.locale());
            sendAfterCommit(layout(locale, t)
                    .preheader(messages.get(locale, "mail.membership-confirm.preheader"))
                    .heading(messages.get(locale, "mail.membership-confirm.heading", t.name()))
                    .text(messages.get(locale, "mail.membership-confirm.body", user.displayName(), t.name()))
                    .action(messages.get(locale, "mail.membership-confirm.action"), link, messages.get(locale, "mail.layout.fallback"))
                    .note(messages.get(locale, "mail.membership-confirm.note", ttl.toHours()))
                    .build(user.email(), messages.get(locale, "mail.membership-confirm.subject", t.name())), "confirmación de membresía", user.id());
        });
    }

    @Override
    @Transactional
    public UUID consumeConfirmation(String rawToken) {
        Instant now = Instant.now();
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken)).orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        if (tokens.consume(token.getId(), now) != 1) throw new DomainException(ErrorCode.TOKEN_INVALID);
        // The link shares a table with password recovery: it only confirms an account that is still PENDING. A recovery link
        // (ACTIVE accounts) activates nothing; the exception rolls back the consumption and that link remains usable for its own purpose.
        requireStatus(token.getUserId(), UserAccount.UserStatusView.PENDING);
        return token.getUserId();
    }

    /**
     * Function: requireStatus
     *
     * 401 {@code TOKEN_INVALID} (uniform) if the link's account does not exist or is not in {@code status}.
     */
    private void requireStatus(UUID userId, UserAccount.UserStatusView status) {
        if (accounts.findById(userId).filter(u -> u.status() == status).isEmpty()) throw new DomainException(ErrorCode.TOKEN_INVALID);
    }

    /**
     * Function: onUserCreated
     *
     * Welcome for an account created by an administrator: «create password» link (the same flow as recovery,
     * valid for {@code app.auth.welcome-link-ttl}) so that the person does not depend on the temporary password. In the account's
     * language, not the administrator's. An inactive account receives nothing.
     */
    @EventListener
    @Transactional
    public void onUserCreated(UserCreated event) {
        if (!event.sendWelcome()) return;
        accounts.findById(event.userId()).filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE).ifPresent(user ->
                sendAfterCommit(welcome(user, tenants.require()), "bienvenida", user.id()));
    }

    /**
     * Function: sendBulk
     *
     * Welcome for bulk upload: the same email as {@link #onUserCreated}, through the bulk lane. The link is stored in its own
     * transaction (REQUIRES_NEW) committed before the email is delivered, so that a link that is later rolled back never goes out;
     * the mail service's exception reaches the caller.
     */
    @Override
    public boolean sendBulk(UUID userId) {
        TenantInfo t = tenants.require();
        EmailMessage message = ownTransaction.execute(s -> accounts.findById(userId)
                .filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE)
                .map(user -> welcome(user, t))
                .orElse(null));
        if (message == null) return false;
        email.sendBulk(t.id(), message);
        return true;
    }

    /**
     * Function: welcome
     *
     * Welcome email with a new «create password» link of {@code app.auth.welcome-link-ttl}, in the account's language.
     */
    private EmailMessage welcome(UserAccount user, TenantInfo t) {
        String link = issueLink(user.id(), props.welcomeLinkTtl(), t, props.resetPath());
        Locale locale = Locale.forLanguageTag(user.locale() == null ? "es" : user.locale());
        return layout(locale, t)
                .preheader(messages.get(locale, "mail.welcome-user.preheader"))
                .heading(messages.get(locale, "mail.welcome-user.heading", t.name()))
                .text(messages.get(locale, "mail.welcome-user.body", user.displayName(), t.name()))
                .detail(messages.get(locale, "mail.welcome-user.username"), user.username())
                .detail(messages.get(locale, "mail.welcome-user.email"), user.email())
                .action(messages.get(locale, "mail.welcome-user.action"), link, messages.get(locale, "mail.layout.fallback"))
                .note(messages.get(locale, "mail.welcome-user.note", props.welcomeLinkTtl().toDays(), "https://" + t.primaryHostname()))
                .build(user.email(), messages.get(locale, "mail.welcome-user.subject", t.name()));
    }

    /**
     * Function: notifyPasswordChanged
     *
     * Security notice after changing the password (through recovery or from the profile): if it was not the person, they can
     * recover the account. Inside a transaction it goes out after the commit; outside, immediately. Never fails the caller.
     *
     * Parameters:
     *
     *    userId - Account whose password changed.
     */
    public void notifyPasswordChanged(UUID userId) {
        accounts.findById(userId).ifPresent(user -> {
            TenantInfo t = tenants.require();
            Locale locale = Locale.forLanguageTag(user.locale() == null ? "es" : user.locale());
            sendAfterCommit(layout(locale, t)
                    .preheader(messages.get(locale, "mail.password-changed.preheader"))
                    .heading(messages.get(locale, "mail.password-changed.heading"))
                    .text(messages.get(locale, "mail.password-changed.body", user.displayName(), t.name()))
                    .action(messages.get(locale, "mail.password-changed.action"), "https://" + t.primaryHostname() + "/forgot-password",
                            messages.get(locale, "mail.layout.fallback"))
                    .build(user.email(), messages.get(locale, "mail.password-changed.subject", t.name())), "cambio de contraseña", user.id());
        });
    }

    /**
     * Function: layout
     *
     * Template with the institution as the brand and the common footer.
     */
    private EmailLayout layout(Locale locale, TenantInfo t) {
        return EmailLayout.of(t.name()).lang(locale.toLanguageTag()).footer(messages.get(locale, "mail.layout.footer", t.name()));
    }

    /**
     * Function: issueLink
     *
     * Invalidates the account's pending links and stores a new one (only its hash); returns the URL with the token in the clear.
     */
    private String issueLink(UUID userId, Duration ttl, TenantInfo t, String path) {
        byte[] b = new byte[32];
        random.nextBytes(b);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        Instant now = Instant.now();
        tokens.invalidateOutstanding(userId, now);
        tokens.save(new PasswordResetToken(userId, TokenService.hash(raw), now.plus(ttl)));
        return "https://" + t.primaryHostname() + path + "?token=" + raw;
    }

    private void sendAfterCommit(EmailMessage message, String kind, UUID userId) {
        Runnable send = () -> {
            try {
                email.send(message);
            } catch (RuntimeException e) {
                // best-effort: a mail failure must not distinguish existing accounts from non-existing ones nor roll anything back
                log.warn("No se pudo enviar el correo de {} (usuario {}): {}", kind, userId, e.toString());
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() { send.run(); }
        });
    }

    /**
     * Function: confirm
     *
     * Changes the password with the emailed link. The hash of the new one (Argon2, expensive on purpose) is computed with no open
     * transaction, so as not to hold a pool connection; beforehand it checks, without spending it, that the link is usable, so that an
     * invented, expired or already used one does not cost a computation (the form is public). Then, in a single transaction, the atomic
     * consumption of the token (repeats the check: of several simultaneous confirm calls with the same link only one wins) and the
     * change. If the policy rejects the password (PASSWORD_POLICY) the token is not consumed and remains usable. Returns the user so that
     * the caller clears the failed-attempt lockout once the transaction is committed.
     *
     * Parameters:
     *
     *    rawToken    - Token in the clear from the link.
     *    newPassword - New password in the clear.
     *
     * Returns:
     *
     *    The user whose password changed.
     *
     * Throws:
     *
     *    DomainException with {@code TOKEN_INVALID} if the link does not exist, expired, was used or its account is not active; with
     *    {@code PASSWORD_POLICY} if the password breaks the policy.
     */
    public UUID confirm(String rawToken, String newPassword) {
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken)).filter(t -> t.isUsable(Instant.now()))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        UUID userId = token.getUserId();
        // Only ACTIVE accounts: a membership confirmation link (PENDING account) does not set passwords.
        requireStatus(userId, UserAccount.UserStatusView.ACTIVE);
        PreparedPassword prepared = accounts.preparePassword(newPassword);
        return transaction.execute(status -> {
            if (tokens.consume(token.getId(), Instant.now()) != 1) throw new DomainException(ErrorCode.TOKEN_INVALID);
            requireStatus(userId, UserAccount.UserStatusView.ACTIVE);   // it may have changed while it was being computed: rolls back the consumption
            accounts.changePassword(userId, prepared);
            tokenService.revokeAllForUser(userId);
            notifyPasswordChanged(userId);
            return userId;
        });
    }
}
