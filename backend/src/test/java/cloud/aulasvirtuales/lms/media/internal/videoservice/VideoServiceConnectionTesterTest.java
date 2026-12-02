package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;

import com.kiwikoders.video.VideoServiceException;
import org.junit.jupiter.api.Test;

class VideoServiceConnectionTesterTest {

    static VideoServiceException sdk(int status, String code) { return new VideoServiceException(status, code, "sdk message"); }

    @Test
    void namesComputeHubBlocks() {
        assertThat(VideoServiceConnectionTester.describe(sdk(402, "TENANT_SUSPENDED"))).contains("suspendido en ComputeHub").contains("HTTP 402");
        assertThat(VideoServiceConnectionTester.describe(sdk(403, "SERVICE_DISABLED"))).contains("desactivado en ComputeHub");
        assertThat(VideoServiceConnectionTester.describe(sdk(403, "KEY_SERVICE_MISMATCH"))).contains("clave para «video»");
        assertThat(VideoServiceConnectionTester.describe(sdk(429, "BUDGET_EXCEEDED"))).contains("tope de gasto");
    }

    @Test
    void otherForbiddenStillBlamesTheKey() {
        assertThat(VideoServiceConnectionTester.describe(sdk(403, "FORBIDDEN"))).isEqualTo("El servicio de vídeo rechazó la clave API (HTTP 403)");
        assertThat(VideoServiceConnectionTester.describe(sdk(401, "UNAUTHORIZED"))).isEqualTo("El servicio de vídeo rechazó la clave API (HTTP 401)");
    }
}
