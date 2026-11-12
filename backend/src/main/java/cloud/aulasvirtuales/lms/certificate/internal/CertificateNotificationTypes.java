package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Aviso de certificado emitido (spec frente C §6.6): en la campana y por correo, sin adjunto, con enlace a «Mis certificados».
 * Parámetros: {@code {0}} el tipo ya traducido al idioma de quien lo recibe, {@code {1}} el nombre del curso. Regenerar y revocar no
 * avisan.
 */
@Component
class CertificateNotificationTypes implements NotificationTypes {

    static final String ISSUED = "certificate.issued";
    static final String LINK = "/profile/certificates";

    @Override
    public List<NotificationType> types() {
        return List.of(new NotificationType(ISSUED, NotificationMode.ALL, false));
    }
}
