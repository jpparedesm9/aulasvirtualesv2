package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.internal.NotificationTypeRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ForumNotificationTypesTest extends AbstractIntegrationTest {

    @Autowired NotificationTypeRegistry registry;
    @Autowired ForumNotificationTypes types;

    @Test
    void declaresTheThreeTypesWithExactModeAndMandatoryFlag() {
        assertThat(types.types()).containsExactly(
                new NotificationType("forum.announcement", NotificationMode.ALL, true),
                new NotificationType("forum.reply", NotificationMode.IN_APP, false),
                new NotificationType("forum.moderated", NotificationMode.ALL, true));
    }

    @Test
    void areRegisteredWithoutCodeCollisions() {
        List<String> codes = registry.all().stream().map(NotificationType::code).toList();
        assertThat(codes).contains("forum.announcement", "forum.reply", "forum.moderated").doesNotHaveDuplicates();
    }
}
