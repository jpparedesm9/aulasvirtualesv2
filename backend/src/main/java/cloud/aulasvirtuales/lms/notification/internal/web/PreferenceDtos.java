package cloud.aulasvirtuales.lms.notification.internal.web;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import java.util.List;
import java.util.UUID;

public final class PreferenceDtos {

    private PreferenceDtos() { }

    /** {@code mode} es el efectivo: la preferencia del usuario para el tipo o, si no tiene, {@code defaultMode}. */
    public record PreferenceType(String code, String label, String description, boolean mandatory, NotificationMode defaultMode, NotificationMode mode) { }

    /** Excepción del usuario para un curso (silenciarlo o fijar otro modo). */
    public record MutedCourse(UUID courseId, NotificationMode mode) { }

    public record PreferencesView(List<PreferenceType> types, List<MutedCourse> courses) { }

    /** {@code mode} {@code null} borra la excepción. */
    public record ModeRequest(NotificationMode mode) { }
}
