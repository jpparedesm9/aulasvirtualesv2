package cloud.aulasvirtuales.lms.notification.internal;

import java.time.Instant;
import org.springframework.stereotype.Component;

/** Cuerpo de la tarea periódica de retención: actúa sobre la institución del contexto. */
@Component
class NotificationJobs {
    private final NotificationStore store;
    private final NotificationProperties props;

    NotificationJobs(NotificationStore store, NotificationProperties props) {
        this.store = store;
        this.props = props;
    }

    /** Borra los avisos de la institución actual con más antigüedad que la retención configurada; devuelve cuántos. */
    int cleanup() {
        return store.deleteOlderThan(Instant.now().minus(props.retention()));
    }
}
