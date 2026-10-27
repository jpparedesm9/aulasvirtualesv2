package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Tabla de destino de §3.2: proveedor asignado × servicio configurado × Bunny configurado. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoServiceProviderSelectionTest extends VideoServiceFlowSupport {

    @AfterEach
    void clearOthers() {
        BunnyTestSettings.clear(settings, rootId);
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(rootId, k);
    }

    private void configure(boolean service, boolean bunnyConfigured) {
        if (service) VideoServiceTestSettings.configure(settings, rootId, FakeVideoService.get().baseUrl()); else VideoServiceTestSettings.clear(settings, rootId);
        if (bunnyConfigured) BunnyTestSettings.configure(settings, rootId); else BunnyTestSettings.clear(settings, rootId);
    }

    private void expect(MediaProvider assigned, boolean service, boolean bunny, String destination) {
        setVideoProvider(assigned);
        configure(service, bunny);
        assertThat(quota("videoProvider")).as("%s service=%s bunny=%s", assigned, service, bunny).isEqualTo(destination);
    }

    @Test
    void defaultGoesToVideoServiceWhenConfigured() { expect(null, true, false, "VIDEO_SERVICE"); expect(null, true, true, "VIDEO_SERVICE"); }

    @Test
    void defaultFallsBackToS3WithoutService() { expect(null, false, false, "S3"); expect(null, false, true, "S3"); }

    @Test
    void videoServiceAssignedNeedsTheService() { expect(MediaProvider.VIDEO_SERVICE, true, false, "VIDEO_SERVICE"); expect(MediaProvider.VIDEO_SERVICE, false, true, "S3"); }

    @Test
    void bunnyAssignedNeedsBunnyConfigured() { expect(MediaProvider.BUNNY, true, true, "BUNNY"); expect(MediaProvider.BUNNY, true, false, "S3"); }

    @Test
    void s3AssignedIsAlwaysS3() { expect(MediaProvider.S3, true, true, "S3"); }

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
