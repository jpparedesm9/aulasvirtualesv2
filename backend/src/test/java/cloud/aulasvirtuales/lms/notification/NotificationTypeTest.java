package cloud.aulasvirtuales.lms.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NotificationTypeTest {

    @ParameterizedTest
    @ValueSource(strings = {"Forum.Reply", "", "1forum", ".forum", "forum reply"})
    void invalidCodesAreRejected(String code) {
        assertThatThrownBy(() -> new NotificationType(code, NotificationMode.ALL, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullCodeAndNullDefaultModeAreRejected() {
        assertThatThrownBy(() -> new NotificationType(null, NotificationMode.ALL, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationType("forum.reply", null, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void codeOf65CharactersIsRejectedAnd64IsAccepted() {
        assertThatThrownBy(() -> new NotificationType("a".repeat(65), NotificationMode.ALL, false)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new NotificationType("a".repeat(64), NotificationMode.ALL, false).code()).hasSize(64);
    }

    @Test
    void mandatoryTypeCannotDefaultToNone() {
        assertThatThrownBy(() -> new NotificationType("system.test", NotificationMode.NONE, true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new NotificationType("system.test", NotificationMode.IN_APP, true).mandatory()).isTrue();
    }

    @Test
    void optionalTypeMayDefaultToNone() {
        assertThat(new NotificationType("forum.reply", NotificationMode.NONE, false).defaultMode()).isEqualTo(NotificationMode.NONE);
    }
}
