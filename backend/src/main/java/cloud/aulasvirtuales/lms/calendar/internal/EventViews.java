package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class EventViews {
    public record Author(UUID id, String name) { }
    public record EventView(UUID id, UUID courseId, String courseName, String title, String description, Instant startsAt, Instant endsAt,
                            int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress,
                            String coverUrl, Author createdBy, boolean canEdit, int sequence,
                            SeriesView series, boolean detached) { }
    /** {@code startDate}: día local del ancla de la regla (el resumen y «tras N veces» cuentan desde él). */
    public record SeriesView(UUID id, String freq, int interval, List<String> weekdays, LocalDate until, Integer count, LocalDate startDate) { }
    private EventViews() { }
}
