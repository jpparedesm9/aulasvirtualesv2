package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class ForumPropertiesTest {

    @Configuration
    @EnableConfigurationProperties(ForumProperties.class)
    static class Config { }

    private static ForumProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("app.forum", ForumProperties.class);
    }

    @Test
    void defaultsMatchTheDesign() {
        // @DefaultValue solo se aplica al enlazar, no con new: por eso se usa el Binder
        ForumProperties p = bind(Map.of());

        assertThat(p.editWindow()).isEqualTo(Duration.ofMinutes(15));
        assertThat(p.reportRetention()).isEqualTo(Duration.ofDays(90));
        assertThat(p.cleanupDelay()).isEqualTo(Duration.ofHours(24));
        assertThat(p.cleanupInitialDelay()).isEqualTo(Duration.ofMinutes(10));
        assertThat(p.activityTick()).isEqualTo(Duration.ofMinutes(15));
        assertThat(p.activityInitialDelay()).isEqualTo(Duration.ofMinutes(1));
        assertThat(p.reminderLead()).isEqualTo(Duration.ofHours(24));
        assertThat(p.defaultPageSize()).isEqualTo(20);
        assertThat(p.maxPageSize()).isEqualTo(50);
    }

    @Test
    void applicationYmlBindsUnderAppForum() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(Config.class)
                .run(ctx -> {
                    ForumProperties p = ctx.getBean(ForumProperties.class);
                    assertThat(p.editWindow()).isEqualTo(Duration.ofMinutes(15));
                    assertThat(p.reportRetention()).isEqualTo(Duration.ofDays(90));
                    assertThat(p.activityTick()).isEqualTo(Duration.ofMinutes(15));
                    assertThat(p.reminderLead()).isEqualTo(Duration.ofHours(24));
                    assertThat(p.defaultPageSize()).isEqualTo(20);
                    assertThat(p.maxPageSize()).isEqualTo(50);
                    assertThat(ctx.getEnvironment().containsProperty("app.forum.edit-window")).isTrue();
                });
    }

    @Test
    void nonPositiveValuesAreRejectedNamingTheProperty() {
        assertThatThrownBy(() -> bind(Map.of("app.forum.edit-window", "0s"))).hasRootCauseMessage("app.forum.edit-window debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.forum.report-retention", "0s"))).hasRootCauseMessage("app.forum.report-retention debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.forum.cleanup-delay", "-1s"))).hasRootCauseMessage("app.forum.cleanup-delay debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.forum.cleanup-initial-delay", "0s"))).hasRootCauseMessage("app.forum.cleanup-initial-delay debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.forum.activity-tick", "0s"))).hasRootCauseMessage("app.forum.activity-tick debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.forum.reminder-lead", "-1h"))).hasRootCauseMessage("app.forum.reminder-lead debe ser mayor que cero");
        assertThatThrownBy(() -> bind(Map.of("app.forum.default-page-size", "0"))).hasRootCauseMessage("app.forum.default-page-size debe ser al menos 1");
        assertThatThrownBy(() -> bind(Map.of("app.forum.max-page-size", "-1"))).hasRootCauseMessage("app.forum.max-page-size debe ser al menos 1");
    }

    @Test
    void defaultPageSizeCannotExceedMaxPageSize() {
        assertThatThrownBy(() -> bind(Map.of("app.forum.default-page-size", "60")))
                .hasRootCauseMessage("app.forum.default-page-size no puede superar max-page-size");
    }
}
