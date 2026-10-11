package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Proveedor «log»: no envía nada, solo registra el correo. Es el valor por defecto (una instalación sin proveedor arranca y
 * funciona en desarrollo). Siempre registra {@code to} y {@code subject}; el cuerpo, que puede llevar enlaces de
 * restablecimiento, solo si {@code app.mail.log-body} es true (false en prod).
 */
@Component
public class LogEmailProvider implements EmailProvider {
    private static final Logger log = LoggerFactory.getLogger(LogEmailProvider.class);

    private final boolean logBody;

    public LogEmailProvider(MailProperties props) {
        this.logBody = props.logBody();
    }

    @Override
    public String id() { return MailConfig.LOG; }

    @Override
    public void send(MailConfig config, EmailMessage m) {
        if (logBody) {
            log.info("EMAIL to={} subject={}\n{}", m.to(), m.subject(), m.body());
        } else {
            log.info("EMAIL to={} subject={} (cuerpo omitido: app.mail.log-body=false)", m.to(), m.subject());
        }
    }

    @Override
    public String verify(MailConfig config) {
        return "Modo solo registro: los correos se escriben en el log y no se envían";
    }
}
