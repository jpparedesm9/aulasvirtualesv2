package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.MutedCourse;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.PreferenceType;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.PreferencesView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Preferencias de aviso del propio usuario (spec §6): excepciones al modo por defecto, por tipo o por curso. */
@Service
public class NotificationPreferences {

    private static final String SYSTEM_PREFIX = "system.";

    private final PreferenceStore store;
    private final NotificationTypeRegistry registry;
    private final Courses courses;
    private final Messages messages;

    public NotificationPreferences(PreferenceStore store, NotificationTypeRegistry registry, Courses courses, Messages messages) {
        this.store = store;
        this.registry = registry;
        this.courses = courses;
        this.messages = messages;
    }

    /** Los tipos configurables (no los {@code system.*}) con su modo efectivo, y las excepciones por curso. */
    public PreferencesView get(UUID userId, Locale locale) {
        List<PreferenceStore.Pref> prefs = store.listForUser(userId);
        Map<String, NotificationMode> byType = new HashMap<>();
        prefs.stream().filter(p -> p.type() != null).forEach(p -> byType.put(p.type(), p.mode()));
        List<PreferenceType> types = registry.all().stream().filter(t -> !isSystem(t.code()))
                .map(t -> new PreferenceType(t.code(), messages.get(locale, key(t, "pref.label")), messages.get(locale, key(t, "pref.description")),
                        t.mandatory(), t.defaultMode(), byType.getOrDefault(t.code(), t.defaultMode())))
                .toList();
        List<MutedCourse> muted = prefs.stream().filter(p -> p.courseId() != null).map(p -> new MutedCourse(p.courseId(), p.mode())).toList();
        return new PreferencesView(types, muted);
    }

    /**
     * @param mode {@code null} borra la excepción
     * @throws DomainException {@code NOT_FOUND} si el tipo no existe o es de sistema; {@code VALIDATION} si es obligatorio
     */
    public void setType(UUID userId, String code, NotificationMode mode) {
        NotificationType type = registry.find(code).filter(t -> !isSystem(t.code())).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (type.mandatory()) throw new DomainException(ErrorCode.VALIDATION);
        if (mode == null) store.clearType(userId, code);
        else store.setType(userId, code, mode);
    }

    /**
     * @param mode {@code null} borra la excepción
     * @throws DomainException {@code NOT_FOUND} si el curso no existe o no es visible en la institución
     */
    public void setCourse(UUID userId, UUID courseId, NotificationMode mode) {
        if (courses.find(courseId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        if (mode == null) store.clearCourse(userId, courseId);
        else store.setCourse(userId, courseId, mode);
    }

    private static boolean isSystem(String code) { return code.startsWith(SYSTEM_PREFIX); }

    private static String key(NotificationType type, String suffix) { return "notification." + type.code() + "." + suffix; }
}
