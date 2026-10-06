package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class RecordingEmailSender implements EmailSender {
    private final List<EmailMessage> sent = new CopyOnWriteArrayList<>();
    @Override public void send(EmailMessage message) { sent.add(message); }
    public List<EmailMessage> sent() { return sent; }
    public void clear() { sent.clear(); }
}
