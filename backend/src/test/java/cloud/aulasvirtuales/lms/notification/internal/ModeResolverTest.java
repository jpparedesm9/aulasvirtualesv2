package cloud.aulasvirtuales.lms.notification.internal;

import static cloud.aulasvirtuales.lms.notification.NotificationMode.ALL;
import static cloud.aulasvirtuales.lms.notification.NotificationMode.IN_APP;
import static cloud.aulasvirtuales.lms.notification.NotificationMode.NONE;
import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import org.junit.jupiter.api.Test;

class ModeResolverTest {

    private static final NotificationType OPTIONAL_ALL = new NotificationType("forum.reply", ALL, false);
    private static final NotificationType MANDATORY_ALL = new NotificationType("system.test", ALL, true);

    private static NotificationMode resolve(NotificationType type, NotificationMode course, NotificationMode typePref) {
        return ModeResolver.resolve(type, course, typePref);
    }

    @Test
    void mandatoryTypeIgnoresEveryPreference() {
        assertThat(resolve(MANDATORY_ALL, NONE, null)).isEqualTo(ALL);
        assertThat(resolve(MANDATORY_ALL, null, NONE)).isEqualTo(ALL);
        assertThat(resolve(MANDATORY_ALL, IN_APP, NONE)).isEqualTo(ALL);
    }

    @Test
    void coursePreferenceBeatsTypePreference() {
        assertThat(resolve(OPTIONAL_ALL, NONE, ALL)).isEqualTo(NONE);
        assertThat(resolve(OPTIONAL_ALL, ALL, NONE)).isEqualTo(ALL);
    }

    @Test
    void typePreferenceBeatsTheDefaultWhenThereIsNoCoursePreference() {
        assertThat(resolve(OPTIONAL_ALL, null, IN_APP)).isEqualTo(IN_APP);
    }

    @Test
    void withoutPreferencesTheTypeDefaultApplies() {
        assertThat(resolve(OPTIONAL_ALL, null, null)).isEqualTo(ALL);
        assertThat(resolve(new NotificationType("forum.reply", NONE, false), null, null)).isEqualTo(NONE);
    }
}
