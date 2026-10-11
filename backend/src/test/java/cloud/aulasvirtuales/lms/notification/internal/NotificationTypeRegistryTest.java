package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.junit.jupiter.api.Test;

class NotificationTypeRegistryTest {

    private static NotificationTypes provider(String... codes) {
        List<NotificationType> types = java.util.Arrays.stream(codes).map(c -> new NotificationType(c, NotificationMode.ALL, false)).toList();
        return () -> types;
    }

    @Test
    void duplicatedCodeAcrossProvidersFailsAtConstruction() {
        assertThatThrownBy(() -> new NotificationTypeRegistry(List.of(provider("forum.reply"), provider("forum.reply"))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("forum.reply");
    }

    @Test
    void duplicatedCodeInsideOneProviderFailsToo() {
        assertThatThrownBy(() -> new NotificationTypeRegistry(List.of(provider("a.b", "a.b")))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void requireOfUnknownCodeThrowsAndFindIsEmpty() {
        NotificationTypeRegistry registry = new NotificationTypeRegistry(List.of(provider("forum.reply")));

        assertThatThrownBy(() -> registry.require("nope")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nope");
        assertThat(registry.find("nope")).isEmpty();
        assertThat(registry.find("forum.reply")).isPresent();
        assertThat(registry.require("forum.reply").code()).isEqualTo("forum.reply");
    }

    @Test
    void allIsSortedByCodeAndIncludesTheSystemType() {
        NotificationTypeRegistry registry = new NotificationTypeRegistry(
                List.of(provider("zeta.x", "alpha.y"), new SystemNotificationTypes()));

        assertThat(registry.all()).extracting(NotificationType::code).containsExactly("alpha.y", "system.test", "zeta.x");
    }

    @Test
    void systemTestIsMandatoryAndImmediate() {
        NotificationType type = new NotificationTypeRegistry(List.of(new SystemNotificationTypes())).require("system.test");

        assertThat(type.defaultMode()).isEqualTo(NotificationMode.ALL);
        assertThat(type.mandatory()).isTrue();
    }
}
