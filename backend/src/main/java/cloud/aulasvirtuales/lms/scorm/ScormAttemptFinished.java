package cloud.aulasvirtuales.lms.scorm;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: ScormAttemptFinished
 *
 * Event: an attempt at a SCORM activity was finished: all the tracked modules are completed or passed. It is published in the
 * transaction of the save that finished it (never in staff preview). {@code at}: the time of that save.
 */
public record ScormAttemptFinished(UUID courseId, UUID itemId, UUID userId, UUID attemptId, Instant at) { }
