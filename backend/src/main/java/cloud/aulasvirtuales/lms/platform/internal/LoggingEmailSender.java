package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * {@link EmailSender} por defecto: no envía nada, solo registra el correo en el log. Siempre está activo (así el perfil
 * {@code prod} arranca) y avisa con un WARN al iniciar. Para enviar correo real hay que aportar otro bean
 * {@code EmailSender} marcado {@code @Primary} (SMTP/API); ver docs/deploy.md.
 *
 * <p>Siempre registra {@code to} y {@code subject}; el cuerpo (que puede contener enlaces de restablecimiento) solo si
 * {@code app.mail.log-body} es true (por defecto true; false en prod).
 */
@Component
public class LoggingEmailSender implements EmailSender, ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    private final boolean logBody;

    public LoggingEmailSender(@Value("${app.mail.log-body:true}") boolean logBody) {
        this.logBody = logBody;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.warn("No hay proveedor de correo real configurado: los correos solo se registran en el log");
    }

    @Override
    public void send(EmailMessage m) {
        if (logBody) {
            log.info("EMAIL to={} subject={}\n{}", m.to(), m.subject(), m.body());
        } else {
            log.info("EMAIL to={} subject={} (cuerpo omitido: app.mail.log-body=false)", m.to(), m.subject());
        }
    }
}
