package cloud.aulasvirtuales.lms.assignment;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: AssignmentReturned
 *
 * A graded submission was returned (its grade was removed so the student can replace it). It is published in the same transaction
 * as {@code returnSubmission}; returning a submission that no longer had a grade publishes nothing.
 */
public record AssignmentReturned(UUID courseId, UUID itemId, UUID userId, Instant at) { }
