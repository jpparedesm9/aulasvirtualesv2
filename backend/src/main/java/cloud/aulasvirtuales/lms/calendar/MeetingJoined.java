package cloud.aulasvirtuales.lms.calendar;

import java.util.UUID;

/**
 * Class: MeetingJoined
 *
 * Event: the person joined the online meeting of a course event ({@code MeetingService.join}, after recording the entry). It is published on
 * every entry, also when re-entering; institution events (without a course) do not publish it. No enclosing transaction: whoever
 * listens to it opens its own.
 */
public record MeetingJoined(UUID eventId, UUID courseId, UUID userId) { }
