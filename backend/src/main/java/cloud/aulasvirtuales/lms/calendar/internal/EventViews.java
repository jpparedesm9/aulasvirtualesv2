package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class EventViews {
    public record Author(UUID id, String name) { }
    /**
     * {@code canEdit}: puede editarlo ahora (baja a {@code false} en un curso de solo lectura). {@code canViewAsEditor}: tiene el permiso de
     * editarlo sin mirar el periodo; decide solo lecturas de quien edita (asistentes, grabaciones), nunca una escritura.
     */
    public record EventView(UUID id, UUID courseId, String courseName, String title, String description, Instant startsAt, Instant endsAt,
                            int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress,
                            String coverUrl, Author createdBy, boolean canEdit, boolean canViewAsEditor, int sequence,
                            SeriesView series, boolean detached, Attendance attendance, CohortView cohort, MeetingView meeting,
                            SectionView section, GroupView group) { }
    /**
     * La reunión en la plataforma (nula sin proveedor). {@code live}: ya empezó y no terminó; {@code joinable}: ahora está dentro de la ventana de
     * entrada ({@code opensAt}..{@code closesAt}). El id de la reunión en el proveedor es interno y no se expone.
     */
    public record MeetingView(String provider, boolean live, boolean joinable, Instant opensAt, Instant closesAt) { }
    /** La cohorte a la que se limita el evento (nula en la vista = todo el curso o toda la institución). */
    public record CohortView(UUID id, String name) { }
    /** El paralelo al que se dirige el evento (nulo en la vista = todo el curso). */
    public record GroupView(UUID id, String name) { }
    /** La unidad (sección del curso) del evento; nula sin unidad o si quien consulta no puede ver una que aún no está publicada. */
    public record SectionView(UUID id, String title, int position) { }
    /** {@code startDate}: día local del ancla de la regla (el resumen y «tras N veces» cuentan desde él). */
    public record SeriesView(UUID id, String freq, int interval, List<String> weekdays, LocalDate until, Integer count, LocalDate startDate) { }
    /**
     * Totales de asistencia (todas las respuestas guardadas), la respuesta propia ({@code GOING}, {@code NOT_GOING} o nula) y si quien
     * consulta puede responder ahora: es de la audiencia y el evento no terminó.
     */
    public record Attendance(int going, int notGoing, String mine, boolean canRespond) { }
    public record Attendee(UUID id, String name) { }
    /** Lista para quien edita el evento: quién asistirá, quién no y cuántos de la audiencia actual no respondieron. */
    public record Attendees(List<Attendee> going, List<Attendee> notGoing, int noResponse) { }
    private EventViews() { }
}
