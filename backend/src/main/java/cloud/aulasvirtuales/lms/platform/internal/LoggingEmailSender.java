package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Solo desarrollo/pruebas: vuelca el cuerpo completo del correo (incluidos enlaces de restablecimiento) al log.
 * En producción hace falta un {@link EmailSender} real (SMTP/API); sin él el contexto no arranca, a propósito.
 */
@Component
@Profile("!prod")
public class LoggingEmailSender implements EmailSender {
    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public void send(EmailMessage m) {
        log.info("EMAIL to={} subject={}\n{}", m.to(), m.subject(), m.body());
    }
}
