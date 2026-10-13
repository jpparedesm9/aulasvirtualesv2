package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.internal.NotificationTypeRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AssignmentNotificationTypesTest extends AbstractIntegrationTest {

    @Autowired NotificationTypeRegistry registry;
    @Autowired AssignmentNotificationTypes types;

    @Test
    void typesRegisteredWithExactModes() {
        assertThat(types.types()).containsExactly(
                new NotificationType("assignment.graded", NotificationMode.ALL, false),
                new NotificationType("assignment.reminder", NotificationMode.ALL, false),
                new NotificationType("assignment.submitted", NotificationMode.NONE, false));
    }

    @Test
    void areRegisteredWithoutCodeCollisions() {
        List<String> codes = registry.all().stream().map(NotificationType::code).toList();
        assertThat(codes).contains("assignment.graded", "assignment.reminder", "assignment.submitted").doesNotHaveDuplicates();
    }
}
