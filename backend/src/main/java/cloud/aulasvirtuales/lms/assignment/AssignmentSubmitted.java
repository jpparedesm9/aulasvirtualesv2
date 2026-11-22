package cloud.aulasvirtuales.lms.assignment;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: AssignmentSubmitted
 *
 * The student submitted (or replaced their submission of) an assignment. Published within the submission transaction; {@code late} says
 * whether the submission was marked as late and {@code at} is the instant of the submission.
 */
public record AssignmentSubmitted(UUID courseId, UUID itemId, UUID userId, boolean late, Instant at) { }
