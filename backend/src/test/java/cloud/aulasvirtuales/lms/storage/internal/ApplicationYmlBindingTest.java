package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;

/** Loads the main application.yml and pins that each block hangs from its own prefix (a wrong indentation gives no startup error). */
class ApplicationYmlBindingTest {

    @Configuration
    @EnableConfigurationProperties({StorageProperties.class, EdgeDeliveryProperties.class, MaterialUploadProperties.class,
            ForumUploadProperties.class, AssignmentUploadProperties.class,
            cloud.aulasvirtuales.lms.media.internal.YouTubeProperties.class,
            cloud.aulasvirtuales.lms.tenancy.TenancyProperties.class})
    static class Config { }

    @Test
    void storageMaterialAndYouTubeBindFromTheirOwnPrefixes() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(Config.class)
                .run(ctx -> {
                    assertThat(ctx.getBean(StorageProperties.class).conditionalPut()).isTrue();
                    assertThat(ctx.getBean(StorageProperties.class).maxUploadBytes()).isEqualTo(10_485_760L);
                    assertThat(ctx.getBean(MaterialUploadProperties.class).maxUploadBytes()).isEqualTo(1_073_741_824L);
                    assertThat(ctx.getBean(EdgeDeliveryProperties.class).enabled()).isFalse();
                    assertThat(ctx.getBean(EdgeDeliveryProperties.class).ttl()).isEqualTo(Duration.ofHours(1));
                    assertThat(ctx.getBean(ForumUploadProperties.class).maxAttachmentBytes()).isEqualTo(10_485_760L);
                    assertThat(ctx.getBean(AssignmentUploadProperties.class).maxUploadBytes()).isEqualTo(26_214_400L);
                    var yt = ctx.getBean(cloud.aulasvirtuales.lms.media.internal.YouTubeProperties.class);
                    assertThat(yt.oembedEnabled()).isTrue();
                    assertThat(yt.timeout()).isEqualTo(Duration.ofSeconds(3));
                    assertThat(ctx.getBean(cloud.aulasvirtuales.lms.tenancy.TenancyProperties.class).reservedSlugs()).contains("media", "s3");
                    assertThat(ctx.getEnvironment().containsProperty("app.media.material.max-upload-bytes")).isFalse();
                    assertThat(ctx.getEnvironment().containsProperty("app.media.conditional-put")).isFalse();
                    assertThat(ctx.getEnvironment().getProperty("app.storage.bucket-init.retry", Boolean.class)).isTrue();
                });
    }
}
