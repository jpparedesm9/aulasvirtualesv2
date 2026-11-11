package cloud.aulasvirtuales.lms.shared.mail;

/**
 * El servicio de correo no admitió un correo masivo ({@link EmailSender#sendBulk}): el carril está lleno, la institución agotó su
 * cupo mientras otras esperan, o la aplicación se está apagando. El correo no ha salido ni saldrá; quien necesite que llegue puede
 * reintentarlo más tarde.
 */
public class MailRejectedException extends RuntimeException {
    public MailRejectedException(String message) {
        super(message);
    }
}
