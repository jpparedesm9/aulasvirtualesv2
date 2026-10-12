package cloud.aulasvirtuales.lms.forum.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Resuelve la {@link SpacePolicy} de un espacio: la de su actividad, o {@code Open} si no tiene (el muro). */
@Component
class SpacePolicies {

    private static final SpacePolicy OPEN = new SpacePolicy.Open();

    private final ActivityStore activities;

    SpacePolicies(ActivityStore activities) { this.activities = activities; }

    /** La actividad del espacio, si la hay (el muro y los espacios sin actividad no tienen). */
    @Transactional(readOnly = true)
    Optional<ActivityStore.Row> activityOf(UUID spaceId) { return activities.findBySpace(spaceId); }

    static SpacePolicy of(ActivityStore.Policy policy) {
        return switch (policy) {
            case OPEN -> OPEN;
            case SINGLE_DEBATE -> new SpacePolicy.SingleDebate();
            case ONE_PER_STUDENT -> new SpacePolicy.OnePerStudent();
            case RESPOND_FIRST -> new SpacePolicy.RespondFirst();
        };
    }

    static SpacePolicy of(Optional<ActivityStore.Row> activity) { return activity.map(a -> of(a.policy())).orElse(OPEN); }
}
