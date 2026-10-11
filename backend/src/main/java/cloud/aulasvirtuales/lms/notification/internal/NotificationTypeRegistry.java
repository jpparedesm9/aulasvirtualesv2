package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/** Catálogo de tipos de aviso reunido de todos los {@link NotificationTypes}; un código repetido hace fallar el arranque. */
@Component
public class NotificationTypeRegistry {

    private final Map<String, NotificationType> byCode = new TreeMap<>();

    public NotificationTypeRegistry(List<NotificationTypes> providers) {
        for (NotificationTypes provider : providers) {
            for (NotificationType type : provider.types()) {
                if (byCode.putIfAbsent(type.code(), type) != null) {
                    throw new IllegalStateException("Tipo de aviso duplicado: " + type.code());
                }
            }
        }
    }

    public Optional<NotificationType> find(String code) {
        return Optional.ofNullable(byCode.get(code));
    }

    public NotificationType require(String code) {
        return find(code).orElseThrow(() -> new IllegalArgumentException("Tipo de aviso desconocido: " + code));
    }

    /** Todos los tipos, ordenados por código. */
    public List<NotificationType> all() {
        return List.copyOf(byCode.values());
    }
}
