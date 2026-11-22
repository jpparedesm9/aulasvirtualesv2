package cloud.aulasvirtuales.lms.forum;

import java.util.UUID;

/**
 * Class: ActivityPostPublished
 *
 * Event published (in the same transaction) when someone who does NOT moderate creates a topic or a reply in a forum activity's
 * space. {@code onTime} is {@code true} only if the activity has a due date and the message was created on or before it (the exact
 * limit counts as on time); with no due date it is {@code false}.
 */
public record ActivityPostPublished(UUID userId, UUID courseId, UUID spaceId, UUID postId, boolean onTime) { }
