package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.VideoStatus;
import org.junit.jupiter.api.Test;

/** Solo se interpreta el estado de la API (spec §5): los códigos del webhook (3 = terminado) no coinciden con estos. */
class BunnyStatusTest {

    @Test
    void mapsEveryDocumentedApiCode() {
        assertThat(BunnyStatus.fromApi(0)).contains(VideoStatus.CREATED);
        for (int processing : new int[]{1, 2, 3, 7, 8}) assertThat(BunnyStatus.fromApi(processing)).as("%d", processing).contains(VideoStatus.PROCESSING);
        assertThat(BunnyStatus.fromApi(4)).contains(VideoStatus.READY);
        assertThat(BunnyStatus.fromApi(5)).contains(VideoStatus.FAILED);
        assertThat(BunnyStatus.fromApi(6)).contains(VideoStatus.FAILED);
    }

    @Test
    void unknownCodesChangeNothing() {
        assertThat(BunnyStatus.fromApi(-1)).isEmpty();
        assertThat(BunnyStatus.fromApi(9)).isEmpty();
        assertThat(BunnyStatus.fromApi(42)).isEmpty();
    }
}
