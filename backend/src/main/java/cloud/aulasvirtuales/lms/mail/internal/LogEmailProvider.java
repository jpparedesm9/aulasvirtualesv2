package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Proveedor por defecto: no envía nada, solo registra el correo en el log. Siempre registra {@code to} y {@code subject};
 * el cuerpo (que puede contener enlaces de restablecimiento) solo si {@code app.mail.log-body} es true (por defecto true; false en prod).
 */
@Component
public class LogEmailProvider implements EmailProvider {

    private static final Logger log = LoggerFactory.getLogger(LogEmailProvider.class);

    private final boolean logBody;

    public LogEmailProvider(MailProperties properties) {
        this.logBody = properties.logBody();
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
        return "Proveedor log: los correos solo se registran en el log, no se envían";
    }
}
