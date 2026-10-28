package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.MediaService.RemoteView;
import com.kiwikoders.video.model.AnalysisSummary;
import com.kiwikoders.video.model.Video;
import com.kiwikoders.video.model.Storyboard;
import com.kiwikoders.video.model.SubtitleTrack;
import com.kiwikoders.video.model.VideoError;
import org.junit.jupiter.api.Test;

import java.util.List;

/** Mapeo de la vista {@code GET /v1/videos/:id} del SDK a lo que aplica MediaService: el mismo que hacía el cliente propio. */
class MediaServiceRemoteViewTest {

    static Video video(String status, Double duration, Long bytes, VideoError error, AnalysisSummary analysis) {
        return new Video("vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", status, false, "ext", "col", "T", null, null, duration, null, bytes, error, null,
                null, null, analysis, null, null, List.of());
    }

    @Test
    void fullViewMapsBytesErrorAndAnalysis() {
        RemoteView r = RemoteView.of(video("failed", 90.5, 1234L, new VideoError("UPLOAD_EXPIRED", "m"),
                new AnalysisSummary("van_1", "failed", "transcribe", 3, null, new VideoError("ANALYSIS_FAILED", "m"), null)));
        assertThat(r).isEqualTo(new RemoteView("failed", 90.5, 1234L, "UPLOAD_EXPIRED", "failed", 3, "ANALYSIS_FAILED", List.of(), false));
    }

    @Test
    void absentAnalysisIsNoneAndAbsentFieldsAreNull() {
        assertThat(RemoteView.of(video("processing", null, null, null, null)))
                .isEqualTo(new RemoteView("processing", null, null, null, "none", null, null, List.of(), false));
    }

    @Test
    void analysisWithoutStatusIsNoneAndEmptyCodesAreNull() {
        RemoteView r = RemoteView.of(video(null, null, null, new VideoError("", "m"),
                new AnalysisSummary("van_1", null, null, null, null, new VideoError("", "m"), null)));
        assertThat(r).isEqualTo(new RemoteView("", null, null, null, "none", null, null, List.of(), false));
        assertThat(RemoteView.of(video("ready", null, null, new VideoError(null, null), new AnalysisSummary(null, "ready", null, 2, null, null, null))))
                .isEqualTo(new RemoteView("ready", null, null, null, "ready", 2, null, List.of(), false));
    }

    @Test
    void acceptedCompleteKeepsOnlyTheStatus() {
        assertThat(RemoteView.statusOnly("processing")).isEqualTo(new RemoteView("processing", null, null, null, "none", null, null, List.of(), false));
    }

    static Video withExtras(Storyboard storyboard, List<SubtitleTrack> subtitles) {
        return new Video("vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", "ready", false, "ext", "col", "T", null, null, null, null, null, null, null,
                null, null, null, null, storyboard, subtitles);
    }

    static SubtitleTrack track(String language) { return new SubtitleTrack(language, "transcript"); }

    @Test
    void absentSubtitlesAreAnEmptyListAndAbsentStoryboardIsFalse() {
        RemoteView r = RemoteView.of(withExtras(null, null));
        assertThat(r.subtitleLanguages()).isEmpty();
        assertThat(r.storyboard()).isFalse();
        assertThat(RemoteView.of(withExtras(null, List.of())).subtitleLanguages()).isEmpty();
    }

    @Test
    void subtitleLanguagesKeepArrivalOrderAndStoryboardIsPresence() {
        RemoteView r = RemoteView.of(withExtras(new Storyboard(1, 2, 3, 4, 5, 6, 7), List.of(track("es"), track("en"))));
        assertThat(r.subtitleLanguages()).containsExactly("es", "en");
        assertThat(r.storyboard()).isTrue();
    }

    @Test
    void hostileSubtitleCodesAreDroppedDuplicatesRemovedAndCapped() {
        RemoteView r = RemoteView.of(withExtras(null, List.of(track(" es "), track(""), track("  "), track(null), track("en,fr"),
                track("<script>"), track("x".repeat(17)), track("pt-BR"), track("es"), track("a"), track("b"), track("c"), track("d"),
                track("e"), track("f"), track("g"))));
        assertThat(r.subtitleLanguages()).containsExactly("es", "pt-BR", "a", "b", "c", "d", "e", "f");
    }

    @Test
    void statusOnlyHasNoSubtitles() {
        RemoteView r = RemoteView.statusOnly("processing");
        assertThat(r.subtitleLanguages()).isEmpty();
        assertThat(r.storyboard()).isFalse();
    }
}
