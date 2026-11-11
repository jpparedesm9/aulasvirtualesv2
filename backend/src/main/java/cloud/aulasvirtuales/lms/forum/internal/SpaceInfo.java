package cloud.aulasvirtuales.lms.forum.internal;

import java.util.UUID;

/**
 * Estado del espacio y permisos del llamante para la interfaz. {@code canPost} es la capability (la interfaz la combina con
 * {@code writable}); {@code kind} es {@code WALL} o {@code ACTIVITY}; los indicadores son exactamente los de {@link ForumAccess.Ctx}.
 * {@code courseReadOnly}: el periodo del curso está cerrado (es la causa de que {@code writable} sea falso, y no se puede reabrir).
 */
public record SpaceInfo(UUID courseId, UUID spaceId, String kind, boolean writable, boolean reopened, boolean canPost, boolean canAnnounce,
                        boolean canModerate, boolean canReopen, boolean courseReadOnly) {

    public static SpaceInfo of(ForumAccess.Ctx ctx) {
        return new SpaceInfo(ctx.space().courseId(), ctx.space().id(), ctx.space().kind().name(), ctx.space().writable(), ctx.space().reopened(), ctx.canPost(),
                ctx.canAnnounce(), ctx.canModerate(), ctx.canReopen(), ctx.course().readOnly());
    }
}
