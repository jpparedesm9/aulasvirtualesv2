package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Destination table of §3.2: assigned provider × video service configured. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoServiceProviderSelectionTest extends VideoServiceFlowSupport {

    @AfterEach
    void clearDefaults() {
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(rootId, k);
    }

    private void expect(MediaProvider assigned, boolean configured, String destination) {
        setVideoProvider(assigned);
        if (configured) VideoServiceTestSettings.configure(settings, rootId, FakeVideoService.get().baseUrl());
        else VideoServiceTestSettings.clear(settings, rootId);
        assertThat(quota("videoProvider")).as("%s service=%s", assigned, configured).isEqualTo(destination);
    }

    @Test
    void defaultGoesToVideoServiceWhenConfigured() { expect(null, true, "VIDEO_SERVICE"); }

    @Test
    void defaultFallsBackToS3WithoutService() { expect(null, false, "S3"); }

    @Test
    void videoServiceAssignedNeedsTheService() {
        expect(MediaProvider.VIDEO_SERVICE, true, "VIDEO_SERVICE");
        expect(MediaProvider.VIDEO_SERVICE, false, "S3");
    }

    @Test
    void s3AssignedIsAlwaysS3() { expect(MediaProvider.S3, true, "S3"); }

    @Test
    void videoServiceCapsThePerVideoMaxAtFiveGigabytes() {
        assertThat(quota("maxVideoBytes")).isEqualTo(1_073_741_824);          // por defecto, 1 GiB
        setVideoQuota(null, 20_000_000_000L);
        assertThat(quota("maxVideoBytes")).isEqualTo(5_000_000_000L);
        setVideoQuota(null, 3_000_000_000L);
        assertThat(quota("maxVideoBytes")).isEqualTo(3_000_000_000L);
        setVideoProvider(MediaProvider.S3);                                   // S3 sigue acotado por su tope técnico
        assertThat(quota("maxVideoBytes")).isEqualTo(1_073_741_824);
    }
}
