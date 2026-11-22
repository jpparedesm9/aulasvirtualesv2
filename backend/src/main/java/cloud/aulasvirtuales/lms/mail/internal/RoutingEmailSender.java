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
 * {@link EmailSender} de la aplicación: elige el proveedor según los ajustes vigentes en cada envío y entrega el correo al
 * {@link MailDispatcher}, volviendo de inmediato. Sin ajustes usa el proveedor {@code log} (así el perfil {@code prod}
 * arranca); un proveedor elegido pero incompleto o desconocido falla en el acto y nunca cae al log.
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
     * Avisa al arrancar de lo que se hará con el correo: solo registrarlo, no poder enviarlo o por dónde saldrá.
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
     * Elige el proveedor con los ajustes vigentes en este instante y encola el correo transaccional en el despachador; vuelve de
     * inmediato.
     *
     * Throws:
     *
     *    MailException si el correo no tiene destinatario, el proveedor elegido es desconocido o la configuración está incompleta.
     */
    @Override
    public void send(EmailMessage message) {
        dispatcher.submit(delivery(message));
    }

    /**
     * Function: sendBulk
     *
     * Mismas comprobaciones que {@link #send}; el correo va al carril masivo del despachador, en la subcola del tenant.
     *
     * Throws:
     *
     *    MailRejectedException si el despachador no lo admite (carril lleno, cupo del tenant agotado o apagándose).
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
        // los ajustes se leen una sola vez: un cambio posterior no afecta a un correo ya encolado
        MailConfig c = config.current();
        return new Delivery(provider(c), c, message);
    }

    /**
     * Function: provider
     *
     * Proveedor elegido en {@code c}, si existe y tiene todo lo necesario; si no, {@link MailException}.
     */
    EmailProvider provider(MailConfig c) {
        EmailProvider provider = providers.get(c.effectiveProvider());
        if (provider == null) throw new MailException(0, "Proveedor de correo desconocido: " + c.effectiveProvider());
        List<String> missing = c.missing();
        if (!missing.isEmpty()) throw new MailException(0, "Correo sin configurar: falta " + String.join(", ", missing));
        return provider;
    }
}
