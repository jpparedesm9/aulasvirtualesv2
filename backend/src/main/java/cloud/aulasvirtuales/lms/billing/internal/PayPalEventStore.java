package cloud.aulasvirtuales.lms.billing.internal;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Idempotencia del webhook ({@code paypal_event}, tabla global). Nunca guarda el cuerpo. Cada escritura es una transacción corta propia. */
@Component
public class PayPalEventStore {

    private final JdbcClient jdbc;

    PayPalEventStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** La fila existe aunque el procesamiento falle después. {@code true} si el evento es nuevo. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean insertIfAbsent(String id, String type, String resourceId) {
        return jdbc.sql("INSERT INTO paypal_event (id, event_type, resource_id) VALUES (:id, :type, CAST(:res AS text)) ON CONFLICT (id) DO NOTHING")
                .param("id", id).param("type", type).param("res", resourceId).update() == 1;
    }

    @Transactional(readOnly = true)
    public boolean isProcessed(String id) {
        return jdbc.sql("SELECT processed_at IS NOT NULL FROM paypal_event WHERE id = :id").param("id", id).query(Boolean.class).optional().orElse(false);
    }

    /** Fallo de procesamiento: guarda el error y deja {@code processed_at} como estaba (NULL), así el reintento de PayPal reprocesa. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessed(String id, String error) {
        jdbc.sql("UPDATE paypal_event SET error = CAST(:err AS text) WHERE id = :id").param("id", id).param("err", error).update();
    }

    /** Procesado: {@code processed_at = now()}; {@code note} (puede ser nula) sustituye al error de un intento anterior. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markDone(String id, String note) {
        jdbc.sql("UPDATE paypal_event SET processed_at = now(), error = CAST(:note AS text) WHERE id = :id").param("id", id).param("note", note).update();
    }

    /**
     * ¿Otro evento del mismo tipo y del mismo recurso (p. ej. el mismo reembolso) ya PROCESADO? Es un reenvío de PayPal con otro id de
     * evento. Uno en curso o fallido no cuenta: ante la duda se deja la nota antes que perder un reembolso. Se une a la transacción.
     */
    @Transactional(readOnly = true)
    public boolean processedElsewhere(String id, String type, String resourceId) {
        if (resourceId == null || resourceId.isBlank()) return false;
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM paypal_event WHERE event_type = :type AND resource_id = :res AND id <> :id AND processed_at IS NOT NULL)")
                .param("type", type).param("res", resourceId).param("id", id).query(Boolean.class).single();
    }

    @Transactional(readOnly = true)
    public Optional<String> errorOf(String id) {
        return jdbc.sql("SELECT error FROM paypal_event WHERE id = :id").param("id", id).query(String.class).optional();
    }
}
