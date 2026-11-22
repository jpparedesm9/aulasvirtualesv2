package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Class: GroupLookup
 *
 * Result of looking up a course group («paralelo») by its reference ({@link Roster#resolveGroup}). With a null {@code problem},
 * {@code groupId} is the group; otherwise {@code groupId} is null and {@code problem} is {@link #NOT_FOUND}.
 */
public record GroupLookup(UUID groupId, String problem) {
    /**
     * Constant: NOT_FOUND
     *
     * The same reason the course enrollment import gives when it cannot find the group.
     */
    public static final String NOT_FOUND = "group-not-found";

    public static GroupLookup found(UUID groupId) { return new GroupLookup(groupId, null); }
    public static GroupLookup notFound() { return new GroupLookup(null, NOT_FOUND); }
}
