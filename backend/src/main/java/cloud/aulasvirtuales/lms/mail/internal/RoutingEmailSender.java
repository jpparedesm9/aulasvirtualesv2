package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * El {@link EmailSender} de la aplicación: en cada envío lee {@code mail.provider} (recarga en caliente) y delega en ese
 * {@link EmailProvider}. Si el proveedor elegido está incompleto lanza {@link MailException}: los llamadores actuales tratan el
 * correo como de mejor esfuerzo y lo registran. Nunca cae en silencio al proveedor «log» cuando se eligió uno real.
 */
@Component
public class RoutingEmailSender implements EmailSender, ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(RoutingEmailSender.class);

    private final MailConfigProvider config;
    private final Map<String, EmailProvider> providers;

    public RoutingEmailSender(MailConfigProvider config, List<EmailProvider> providers) {
        this.config = config;
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(EmailProvider::id, Function.identity()));
    }

    @Override
    public void send(EmailMessage message) {
        MailConfig c = config.current();
        provider(c).send(c, message);
    }

    /** Proveedor elegido en {@code c}, listo para enviar; si no, {@link MailException} con lo que falta. */
    public EmailProvider provider(MailConfig c) {
        EmailProvider p = providers.get(c.effectiveProvider());
        if (p == null) throw new MailException(0, "Proveedor de correo desconocido: " + c.effectiveProvider());
        List<String> missing = c.missing();
        if (!missing.isEmpty()) throw new MailException(0, "Correo sin configurar: falta " + String.join(", ", missing));
        return p;
    }

    @Override
    public void run(ApplicationArguments args) {
        MailConfig c = config.current();
        if (MailConfig.LOG.equals(c.effectiveProvider())) {
            log.warn("No hay proveedor de correo real configurado: los correos solo se registran en el log (portal → Ajustes → Correo)");
        } else if (!c.missing().isEmpty()) {
            log.warn("El proveedor de correo «{}» está incompleto (falta {}): los correos fallarán", c.effectiveProvider(), c.missing());
        } else {
            log.info("Correo saliente por «{}» desde {}", c.effectiveProvider(), c.fromAddress());
        }
    }
}
