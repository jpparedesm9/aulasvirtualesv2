package cloud.aulasvirtuales.lms.calendar.internal;

import org.springframework.stereotype.Component;

/** Avisos del calendario; se completa en la tarea de avisos. */
@Component
class EventNotifier {
    void created(EventStore.Row e) { }
    void cancelled(EventStore.Row e) { }
}
