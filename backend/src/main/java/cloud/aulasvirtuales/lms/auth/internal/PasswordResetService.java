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
 * Enlaces de un solo uso enviados por correo: recuperación de contraseña, bienvenida a cuentas creadas por un administrador, confirmación
 * de membresía (cuentas PENDING) y aviso de cambio de contraseña. En base solo se guarda el hash del token; emitir un enlace invalida los
 * pendientes de esa cuenta. Los correos salen tras el commit y sin propagar fallos de envío, para que no distingan cuentas existentes de
 * inexistentes ni retengan una conexión durante SMTP. Los enlaces de confirmación y los de contraseña comparten tabla pero no se
 * intercambian: la confirmación exige cuenta PENDING y la recuperación, ACTIVE.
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
     * Envía el enlace de recuperación (válido 1 hora) si hay una cuenta activa con ese login.
     *
     * Siempre silencioso: no revela si la cuenta existe ni si el correo pudo enviarse. El correo se envía tras el
     * commit (no se retiene la conexión durante SMTP y un commit fallido nunca envía un token muerto).
     *
     * Parameters:
     *
     *    emailAddress - Login (correo o usuario) escrito en el formulario.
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
        // El enlace comparte tabla con la recuperación de contraseña: solo confirma una cuenta que sigue PENDING. Un enlace de
        // recuperación (cuentas ACTIVE) no activa nada; la excepción deshace el consumo y ese enlace sigue sirviendo para lo suyo.
        requireStatus(token.getUserId(), UserAccount.UserStatusView.PENDING);
        return token.getUserId();
    }

    /**
     * Function: requireStatus
     *
     * 401 {@code TOKEN_INVALID} (uniforme) si la cuenta del enlace no existe o no está en {@code status}.
     */
    private void requireStatus(UUID userId, UserAccount.UserStatusView status) {
        if (accounts.findById(userId).filter(u -> u.status() == status).isEmpty()) throw new DomainException(ErrorCode.TOKEN_INVALID);
    }

    /**
     * Function: onUserCreated
     *
     * Bienvenida a una cuenta creada por un administrador: enlace «crear contraseña» (el mismo flujo que la recuperación,
     * válido {@code app.auth.welcome-link-ttl}) para que la persona no dependa de la contraseña temporal. En el idioma de la
     * cuenta, no en el del administrador. Una cuenta no activa no recibe nada.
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
     * Bienvenida de la carga masiva: el mismo correo que {@link #onUserCreated}, por el carril masivo. El enlace se guarda en una
     * transacción propia (REQUIRES_NEW) confirmada antes de entregar el correo, de modo que nunca sale un enlace que luego se deshace;
     * la excepción del servicio de correo llega al llamador.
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
     * Correo de bienvenida con un enlace «crear contraseña» nuevo de {@code app.auth.welcome-link-ttl}, en el idioma de la cuenta.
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
     * Aviso de seguridad tras cambiar la contraseña (por recuperación o desde el perfil): si no fue la persona, puede
     * recuperar la cuenta. Dentro de una transacción sale tras el commit; fuera, en el acto. Nunca falla al llamador.
     *
     * Parameters:
     *
     *    userId - Cuenta cuya contraseña cambió.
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
     * Plantilla con la institución como marca y el pie común.
     */
    private EmailLayout layout(Locale locale, TenantInfo t) {
        return EmailLayout.of(t.name()).lang(locale.toLanguageTag()).footer(messages.get(locale, "mail.layout.footer", t.name()));
    }

    /**
     * Function: issueLink
     *
     * Invalida los enlaces pendientes de la cuenta y guarda uno nuevo (solo su hash); devuelve la URL con el token en claro.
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
                // best-effort: un fallo de correo no debe distinguir cuentas existentes de inexistentes ni deshacer nada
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
     * Cambia la contraseña con el enlace del correo. El hash de la nueva (Argon2, caro a propósito) se calcula sin transacción
     * abierta, para no retener una conexión del pool; antes se mira, sin gastarlo, que el enlace sirve, de modo que uno inventado,
     * vencido o ya usado no cuesta un cálculo (el formulario es público). Después, en una sola transacción, el consumo atómico del
     * token (repite la comprobación: de varios confirm simultáneos con el mismo enlace solo gana uno) y el cambio. Si la política
     * rechaza la contraseña (PASSWORD_POLICY) el token no se consume y sigue siendo utilizable. Devuelve el usuario para que el
     * llamador limpie el bloqueo por intentos fallidos una vez confirmada la transacción.
     *
     * Parameters:
     *
     *    rawToken    - Token en claro del enlace.
     *    newPassword - Contraseña nueva en claro.
     *
     * Returns:
     *
     *    El usuario cuya contraseña cambió.
     *
     * Throws:
     *
     *    DomainException con {@code TOKEN_INVALID} si el enlace no existe, venció, se usó o su cuenta no está activa; con
     *    {@code PASSWORD_POLICY} si la contraseña incumple la política.
     */
    public UUID confirm(String rawToken, String newPassword) {
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken)).filter(t -> t.isUsable(Instant.now()))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        UUID userId = token.getUserId();
        // Solo cuentas ACTIVE: un enlace de confirmación de membresía (cuenta PENDING) no fija contraseñas.
        requireStatus(userId, UserAccount.UserStatusView.ACTIVE);
        PreparedPassword prepared = accounts.preparePassword(newPassword);
        return transaction.execute(status -> {
            if (tokens.consume(token.getId(), Instant.now()) != 1) throw new DomainException(ErrorCode.TOKEN_INVALID);
            requireStatus(userId, UserAccount.UserStatusView.ACTIVE);   // pudo cambiar mientras se calculaba: deshace el consumo
            accounts.changePassword(userId, prepared);
            tokenService.revokeAllForUser(userId);
            notifyPasswordChanged(userId);
            return userId;
        });
    }
}
