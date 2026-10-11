package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class NotificationPropertiesTest {

    private static NotificationProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("app.notifications", NotificationProperties.class);
    }

    @Test
    void defaultsMatchTheDesign() {
        // @DefaultValue solo se aplica al enlazar, no con new: por eso se usa el Binder
        NotificationProperties p = bind(Map.of());

        assertThat(p.retention()).isEqualTo(Duration.ofDays(90));
        assertThat(p.maxEmailPerPublish()).isEqualTo(1500);
        assertThat(p.defaultPageSize()).isEqualTo(20);
        assertThat(p.maxPageSize()).isEqualTo(50);
        assertThat(p.unreadCap()).isEqualTo(100);
        assertThat(p.cleanupDelay()).isEqualTo(Duration.ofHours(24));
        assertThat(p.cleanupInitialDelay()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void nonPositiveValuesAreRejectedNamingTheProperty() {
        assertThatThrownBy(() -> bind(Map.of("app.notifications.retention", "0s"))).hasRootCauseMessage("app.notifications.retention debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.notifications.max-email-per-publish", "0"))).hasRootCauseMessage("app.notifications.max-email-per-publish debe ser al menos 1");
        assertThatThrownBy(() -> bind(Map.of("app.notifications.default-page-size", "0"))).hasRootCauseMessage("app.notifications.default-page-size debe ser al menos 1");
        assertThatThrownBy(() -> bind(Map.of("app.notifications.max-page-size", "-1"))).hasRootCauseMessage("app.notifications.max-page-size debe ser al menos 1");
        assertThatThrownBy(() -> bind(Map.of("app.notifications.unread-cap", "0"))).hasRootCauseMessage("app.notifications.unread-cap debe ser al menos 1");
        assertThatThrownBy(() -> bind(Map.of("app.notifications.cleanup-delay", "-1s"))).hasRootCauseMessage("app.notifications.cleanup-delay debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.notifications.cleanup-initial-delay", "0s"))).hasRootCauseMessage("app.notifications.cleanup-initial-delay debe ser mayor que cero");
    }

    @Test
    void defaultPageSizeCannotExceedMaxPageSize() {
        assertThatThrownBy(() -> bind(Map.of("app.notifications.default-page-size", "60")))
                .hasRootCauseMessage("app.notifications.default-page-size no puede superar max-page-size");
    }
}
