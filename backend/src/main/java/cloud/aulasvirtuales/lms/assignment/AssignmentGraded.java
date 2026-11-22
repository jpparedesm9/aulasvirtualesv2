package cloud.aulasvirtuales.lms.assignment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Class: AssignmentGraded
 *
 * A submission was graded (or regraded). It is published in the grading transaction; returning the submission (removing the
 * grade) publishes nothing. {@code points} is the saved grade and {@code graderId} whoever grades.
 */
public record AssignmentGraded(UUID courseId, UUID itemId, UUID userId, BigDecimal points, UUID graderId, Instant at) { }
