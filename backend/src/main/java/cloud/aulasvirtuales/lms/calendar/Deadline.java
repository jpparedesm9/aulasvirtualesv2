package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: Deadline
 *
 * Deadline of another course activity that the calendar shows as a read-only entry.
 */
public record Deadline(String kind, UUID courseId, UUID itemId, String title, Instant at, String href) { }
