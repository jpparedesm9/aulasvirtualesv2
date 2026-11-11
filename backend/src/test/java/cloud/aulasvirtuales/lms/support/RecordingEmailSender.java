package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.mail.internal.MailException;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.shared.mail.MailRejectedException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class RecordingEmailSender implements EmailSender {
    /** Correo entregado al carril masivo, con la institución a la que se carga. */
    public record BulkMail(UUID tenantId, EmailMessage message) { }

    private final List<EmailMessage> sent = new CopyOnWriteArrayList<>();
    private final List<BulkMail> bulk = new CopyOnWriteArrayList<>();
    private volatile boolean failing;
    private volatile boolean failingBulk;
    private volatile boolean rejectingBulk;

    @Override
    public void send(EmailMessage message) {
        if (failing) throw new IllegalStateException("mail down");
        sent.add(message);
    }

    /**
     * Como el carril masivo real: si el servicio de correo no lo acepta lanza {@link MailException}, y si el carril no lo admite,
     * {@link MailRejectedException}. Lo aceptado queda en {@link #bulk()} y, como en la implementación por defecto, también en
     * {@link #sent()}.
     */
    @Override
    public void sendBulk(UUID tenantId, EmailMessage message) {
        if (failingBulk) throw new MailException(0, "Correo sin configurar: falta la clave del proveedor");
        if (rejectingBulk) throw new MailRejectedException("El carril de avisos no admitió el correo");
        send(message);
        bulk.add(new BulkMail(tenantId, message));   // solo lo que se envió de verdad
    }

    public void failing(boolean failing) { this.failing = failing; }
    /** El carril masivo rechaza los correos con {@link MailException} (servicio de correo sin configurar). */
    public void failingBulk(boolean failingBulk) { this.failingBulk = failingBulk; }
    /** El carril masivo no admite los correos ({@link MailRejectedException}: lleno, cupo agotado o apagándose). */
    public void rejectingBulk(boolean rejectingBulk) { this.rejectingBulk = rejectingBulk; }
    public List<EmailMessage> sent() { return sent; }
    public List<BulkMail> bulk() { return bulk; }
    public void clear() { sent.clear(); bulk.clear(); failing = false; failingBulk = false; rejectingBulk = false; }
}
