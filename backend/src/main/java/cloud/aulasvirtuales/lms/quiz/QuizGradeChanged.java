package cloud.aulasvirtuales.lms.quiz;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: QuizGradeChanged
 *
 * A person's grade on a quiz may have changed: a real attempt has been graded (on submitting it with no practice attempts, on manual
 * grading or on regrading). It is published inside the transaction of the change, like {@code AssignmentGraded}; whoever listens
 * rereads the grade.
 */
public record QuizGradeChanged(UUID courseId, UUID itemId, UUID userId, Instant at) { }
