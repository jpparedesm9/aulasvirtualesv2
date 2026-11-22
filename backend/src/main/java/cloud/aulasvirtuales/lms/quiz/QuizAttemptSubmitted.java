package cloud.aulasvirtuales.lms.quiz;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: QuizAttemptSubmitted
 *
 * A real (non-preview) attempt of a quiz was submitted: by the person, upon being read as expired or by the automatic submission. It is
 * published in the submission's transaction. {@code at}: the submission time (the deadline if it arrived expired).
 */
public record QuizAttemptSubmitted(UUID courseId, UUID itemId, UUID userId, UUID attemptId, Instant at) { }
