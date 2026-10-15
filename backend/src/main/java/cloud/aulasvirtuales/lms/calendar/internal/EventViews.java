package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.util.UUID;

public final class EventViews {
    public record Author(UUID id, String name) { }
    public record EventView(UUID id, UUID courseId, String courseName, String title, String description, Instant startsAt, Instant endsAt,
                            int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress,
                            String coverUrl, Author createdBy, boolean canEdit, int sequence) { }
    private EventViews() { }
}
