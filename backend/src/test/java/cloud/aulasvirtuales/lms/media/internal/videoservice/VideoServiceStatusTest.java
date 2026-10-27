package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.VideoStatus;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class VideoServiceStatusTest {

    @Test
    void mapsTheServiceStatusesOfTheDesignTable() {
        assertThat(VideoServiceStatus.fromApi("awaiting_upload")).contains(VideoStatus.CREATED);
        assertThat(VideoServiceStatus.fromApi("created")).contains(VideoStatus.CREATED);
        assertThat(VideoServiceStatus.fromApi("processing")).contains(VideoStatus.PROCESSING);
        assertThat(VideoServiceStatus.fromApi("ready")).contains(VideoStatus.READY);
        assertThat(VideoServiceStatus.fromApi("failed")).contains(VideoStatus.FAILED);
        assertThat(VideoServiceStatus.fromApi("deleted")).contains(VideoStatus.FAILED);
    }

    @Test
    void anUnknownStatusChangesNothing() {
        assertThat(VideoServiceStatus.fromApi("quantum")).isEqualTo(Optional.empty());
        assertThat(VideoServiceStatus.fromApi("")).isEmpty();
        assertThat(VideoServiceStatus.fromApi(null)).isEmpty();
    }
}
