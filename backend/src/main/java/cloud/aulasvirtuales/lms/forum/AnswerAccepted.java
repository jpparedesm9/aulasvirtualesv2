package cloud.aulasvirtuales.lms.forum;

import java.util.UUID;

/**
 * Class: AnswerAccepted
 *
 * Event published (in the same transaction) when a reply becomes its topic's accepted one. It is not published if the reply already
 * was, if its author no longer exists or if its author can moderate the course forum (whoever moderates does not receive these events).
 */
public record AnswerAccepted(UUID authorId, UUID accepterId, UUID courseId, UUID spaceId, UUID postId) { }
