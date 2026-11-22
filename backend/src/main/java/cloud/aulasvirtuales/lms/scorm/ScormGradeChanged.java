package cloud.aulasvirtuales.lms.scorm;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: ScormGradeChanged
 *
 * Event: a person's grade in a SCORM activity changed: a tracking save or a deletion of attempts. The grade before and
 * after is compared in the same transaction and it is published only if it changed; whoever listens rereads the grade, which is computed on request.
 */
public record ScormGradeChanged(UUID courseId, UUID itemId, UUID userId, Instant at) { }
