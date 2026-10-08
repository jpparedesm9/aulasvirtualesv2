package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import java.time.Instant;

/** Regla única de visibilidad: publicado, o programado cuya fecha ya llegó (aunque la tarea periódica aún no lo haya materializado). */
public final class Publication {
    private Publication() { }

    public static boolean live(PublicationStatus status, Instant publishAt, Instant now) {
        return status == PublicationStatus.PUBLISHED
                || (status == PublicationStatus.SCHEDULED && publishAt != null && !publishAt.isAfter(now));
    }
}
