package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.kiwikoders.video.VideoServiceException;
import org.junit.jupiter.api.Test;

class HubBlocksTest {

    static VideoServiceException sdk(int status, String code) { return new VideoServiceException(status, code, "sdk message"); }

    @Test
    void mapsTheThreeHubBlocks() {
        assertThat(HubBlocks.errorFor(sdk(402, "TENANT_SUSPENDED"))).contains(ErrorCode.VIDEO_SERVICE_SUSPENDED);
        assertThat(HubBlocks.errorFor(sdk(403, "SERVICE_DISABLED"))).contains(ErrorCode.VIDEO_SERVICE_DISABLED);
        assertThat(HubBlocks.errorFor(sdk(429, "BUDGET_EXCEEDED"))).contains(ErrorCode.VIDEO_SERVICE_BUDGET_EXCEEDED);
    }

    @Test
    void onlyTheExactStatusAndCodePair() {
        for (var t : new Object[][] {{429, "RATE_LIMITED"}, {429, "UPLOAD_LIMIT_REACHED"}, {403, "ANALYSIS_NOT_ENABLED"}, {403, "KEY_SERVICE_MISMATCH"},
                {403, "FORBIDDEN"}, {402, "PAYMENT_REQUIRED"}, {409, "TENANT_SUSPENDED"}, {0, "NETWORK_ERROR"}, {500, "SERVICE_DISABLED"}}) {
            assertThat(HubBlocks.errorFor(sdk((Integer) t[0], (String) t[1]))).as("%s %s", t[0], t[1]).isEmpty();
        }
    }

    @Test
    void waitsForTheHubOnlyWhenSuspendedOrDisabled() {
        assertThat(HubBlocks.waitsForTheHub(sdk(402, "TENANT_SUSPENDED"))).isTrue();
        assertThat(HubBlocks.waitsForTheHub(sdk(403, "SERVICE_DISABLED"))).isTrue();
        assertThat(HubBlocks.waitsForTheHub(sdk(429, "BUDGET_EXCEEDED"))).isFalse();
        assertThat(HubBlocks.waitsForTheHub(sdk(403, "KEY_SERVICE_MISMATCH"))).isFalse();
        assertThat(HubBlocks.waitsForTheHub(sdk(404, "NOT_FOUND"))).isFalse();
    }
}
