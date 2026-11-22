package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.mail.internal.MailDispatcher.Delivery;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.shared.mail.MailRejectedException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Class: RoutingEmailSender
 *
 * The application's {@link EmailSender}: picks the provider according to the settings in force at each send and hands the email to the
 * {@link MailDispatcher}, returning immediately. With no settings it uses the {@code log} provider (so the {@code prod} profile
 * starts); a chosen but incomplete or unknown provider fails on the spot and never falls back to the log.
 */
@Component
public class RoutingEmailSender implements EmailSender, ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RoutingEmailSender.class);

    private final MailConfigProvider config;
    private final Map<String, EmailProvider> providers = new LinkedHashMap<>();
    private final MailDispatcher dispatcher;

    public RoutingEmailSender(MailConfigProvider config, List<EmailProvider> providers, MailDispatcher dispatcher) {
        this.config = config;
        providers.forEach(p -> this.providers.put(p.id(), p));
        this.dispatcher = dispatcher;
    }

    /**
     * Function: run
     *
     * Announces on startup what will be done with email: only log it, not be able to send it, or where it will go out.
     */
    @Override
    public void run(ApplicationArguments args) {
        MailConfig c = config.current();
        if (MailConfig.LOG.equals(c.effectiveProvider())) {
            log.warn("No hay proveedor de correo real configurado: los correos solo se registran en el log");
            return;
        }
        try {
            provider(c);
            log.info("Correo: enviando por {} desde {}", c.effectiveProvider(), c.fromAddress());
        } catch (MailException e) {
            log.warn("{}: los envíos de correo fallarán hasta corregirlo", e.getMessage());
        }
    }

    /**
     * Function: send
     *
     * Picks the provider with the settings in force at this instant and enqueues the transactional email in the dispatcher; returns
     * immediately.
     *
     * Throws:
     *
     *    MailException if the email has no recipient, the chosen provider is unknown or the configuration is incomplete.
     */
    @Override
    public void send(EmailMessage message) {
        dispatcher.submit(delivery(message));
    }

    /**
     * Function: sendBulk
     *
     * Same checks as {@link #send}; the email goes to the dispatcher's bulk lane, in the tenant's sub-queue.
     *
     * Throws:
     *
     *    MailRejectedException if the dispatcher does not admit it (lane full, tenant quota used up or shutting down).
     */
    @Override
    public void sendBulk(UUID tenantId, EmailMessage message) {
        Objects.requireNonNull(tenantId, "tenantId");
        if (!dispatcher.submitBulk(tenantId, delivery(message))) {
            throw new MailRejectedException("El carril de avisos no admitió el correo (lleno, cupo de la institución agotado o apagándose)");
        }
    }

    private Delivery delivery(EmailMessage message) {
        if (message.to() == null || message.to().isBlank()) throw new MailException(0, "Correo sin destinatario");
        // the settings are read only once: a later change does not affect an email already enqueued
        MailConfig c = config.current();
        return new Delivery(provider(c), c, message);
    }

    /**
     * Function: provider
     *
     * Provider chosen in {@code c}, if it exists and has everything it needs; otherwise, {@link MailException}.
     */
    EmailProvider provider(MailConfig c) {
        EmailProvider provider = providers.get(c.effectiveProvider());
        if (provider == null) throw new MailException(0, "Proveedor de correo desconocido: " + c.effectiveProvider());
        List<String> missing = c.missing();
        if (!missing.isEmpty()) throw new MailException(0, "Correo sin configurar: falta " + String.join(", ", missing));
        return provider;
    }
}
