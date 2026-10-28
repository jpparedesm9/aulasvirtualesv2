package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Transiciones de estado de un vídeo del servicio propio (spec VIDEO_SERVICE §3.4). Sin base de datos. */
class MediaVideoTest {

    static final String VID = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZ0";

    MediaVideo created() {
        return MediaVideo.videoService(UUID.randomUUID(), VID, "Clase", 1_000L, UUID.randomUUID(), Instant.now().plusSeconds(86_400));
    }

    @Test
    void factoryBuildsACreatedVideoServiceRowWithoutAnAsset() {
        MediaVideo v = created();
        assertThat(v.getProvider()).isEqualTo(MediaProvider.VIDEO_SERVICE);
        assertThat(v.getStatus()).isEqualTo(VideoStatus.CREATED);
        assertThat(v.getExternalId()).isEqualTo(VID);
        assertThat(v.getAssetId()).isNull();
        assertThat(v.getDeclaredSizeBytes()).isEqualTo(1_000L);
        assertThat(v.getUploadExpiresAt()).isNotNull();
        assertThat(v.getAnalysisStatus()).isEqualTo("none");
        assertThat(v.getAnalysisIngestFailures()).isZero();
    }

    @Test
    void applyRemoteVideoServiceNeverLeavesReady() {
        MediaVideo v = created();
        assertThat(v.applyRemoteVideoService(VideoStatus.PROCESSING, null, null, null, null, null, null)).isTrue();
        assertThat(v.getStatus()).isEqualTo(VideoStatus.PROCESSING);
        assertThat(v.getEncodeProgress()).isEqualTo(50);

        assertThat(v.applyRemoteVideoService(VideoStatus.READY, 61.6, 5_000L, null, "queued", 1, null)).isTrue();
        assertThat(v.getStatus()).isEqualTo(VideoStatus.READY);
        assertThat(v.getDurationSeconds()).isEqualTo(62);
        assertThat(v.getSizeBytes()).isEqualTo(5_000L);
        assertThat(v.getEncodeProgress()).isEqualTo(100);
        assertThat(v.getThumbnailUrl()).isNull();

        // un aviso tardío (processing, created o failed) no degrada ni toca la fila
        assertThat(v.applyRemoteVideoService(VideoStatus.PROCESSING, null, null, null, "queued", 1, null)).isFalse();
        assertThat(v.applyRemoteVideoService(VideoStatus.CREATED, null, null, null, "queued", 1, null)).isFalse();
        assertThat(v.applyRemoteVideoService(VideoStatus.FAILED, null, null, "UPLOAD_INVALID", "queued", 1, null)).isFalse();
        assertThat(v.getStatus()).isEqualTo(VideoStatus.READY);
        assertThat(v.getError()).isNull();
        assertThat(v.getDurationSeconds()).isEqualTo(62);

        // el análisis sí avanza después de READY
        assertThat(v.applyRemoteVideoService(VideoStatus.READY, 61.6, 5_000L, null, "ready", 1, null)).isTrue();
        assertThat(v.getAnalysisStatus()).isEqualTo("ready");
        assertThat(v.getStatus()).isEqualTo(VideoStatus.READY);
    }

    @Test
    void createdNeverRegressesFromProcessing() {
        MediaVideo v = created();
        v.applyRemoteVideoService(VideoStatus.PROCESSING, null, null, null, null, null, null);
        v.applyRemoteVideoService(VideoStatus.CREATED, null, null, null, null, null, null);
        assertThat(v.getStatus()).isEqualTo(VideoStatus.PROCESSING);
    }

    @Test
    void failedKeepsTheServiceErrorCode() {
        MediaVideo v = created();
        assertThat(v.applyRemoteVideoService(VideoStatus.FAILED, null, null, "UPLOAD_EXPIRED", null, null, null)).isTrue();
        assertThat(v.getStatus()).isEqualTo(VideoStatus.FAILED);
        assertThat(v.getError()).isEqualTo("UPLOAD_EXPIRED");
    }

    @Test
    void deletedBecomesFailedRemoteDeleted() {
        MediaVideo v = created();
        assertThat(v.applyRemoteVideoService(VideoStatus.FAILED, null, null, "remote-deleted", null, null, null)).isTrue();
        assertThat(v.getStatus()).isEqualTo(VideoStatus.FAILED);
        assertThat(v.getError()).isEqualTo("remote-deleted");
        assertThat(v.applyRemoteVideoService(VideoStatus.FAILED, null, null, "remote-deleted", null, null, null)).isFalse();
    }

    @Test
    void keepsIngestFailedForSameArevAndResetsOnNewArev() {
        MediaVideo v = created();
        v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "failed", 2, "INGEST_FAILED");
        assertThat(v.recordIngestFailure()).isEqualTo(1);
        assertThat(v.recordIngestFailure()).isEqualTo(2);

        // la API sigue diciendo «ready» para el mismo arev: se conserva el fallo de ingesta
        v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "ready", 2, null);
        assertThat(v.getAnalysisStatus()).isEqualTo("failed");
        assertThat(v.getAnalysisError()).isEqualTo("INGEST_FAILED");
        assertThat(v.getAnalysisArev()).isEqualTo(2);
        assertThat(v.getAnalysisIngestFailures()).isEqualTo(2);

        // un arev nuevo sobrescribe todo y reinicia el contador
        v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "ready", 3, null);
        assertThat(v.getAnalysisStatus()).isEqualTo("ready");
        assertThat(v.getAnalysisError()).isNull();
        assertThat(v.getAnalysisArev()).isEqualTo(3);
        assertThat(v.getAnalysisIngestFailures()).isZero();

        v.recordIngestFailure();
        v.resetIngestFailures();
        assertThat(v.getAnalysisIngestFailures()).isZero();
    }

    @Test
    void missingAnalysisMeansNone() {
        MediaVideo v = created();
        v.applyRemoteVideoService(VideoStatus.PROCESSING, null, null, null, null, null, null);
        assertThat(v.getAnalysisStatus()).isEqualTo("none");
        assertThat(v.getAnalysisArev()).isNull();
    }

    @Test
    void analysisRequestedQueuesAFreshAnalysisWithoutTouchingTheVideoState() {
        MediaVideo v = created();
        v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "none", null, null);
        Instant before = v.getUpdatedAt();
        pause();

        v.analysisRequested(1, "queued");

        assertThat(v.getAnalysisStatus()).isEqualTo("queued");
        assertThat(v.getAnalysisArev()).isEqualTo(1);
        assertThat(v.getAnalysisError()).isNull();
        assertThat(v.getAnalysisIngestFailures()).isZero();
        assertThat(v.getStatus()).isEqualTo(VideoStatus.READY);
        assertThat(v.getUpdatedAt()).isAfter(before);
    }

    @Test
    void aStaleRemoteViewNeverMovesTheAnalysisArevBackwards() {
        MediaVideo v = created();
        v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "ready", 1, null);
        v.analysisRequested(2, "queued");

        assertThat(v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "ready", 1, null)).isFalse();   // lectura anterior a la petición

        assertThat(v.getAnalysisStatus()).isEqualTo("queued");
        assertThat(v.getAnalysisArev()).isEqualTo(2);
        assertThat(v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "ready", 2, null)).isTrue();    // la vista al día sí avanza
        assertThat(v.getAnalysisStatus()).isEqualTo("ready");
        assertThat(v.getAnalysisArev()).isEqualTo(2);
    }

    @Test
    void analysisRequestedWithTheSameArevWhileQueuedOrRunningChangesNothing() {
        for (String active : new String[] {"queued", "running"}) {
            MediaVideo v = created();
            v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, active, 4, null);
            v.recordIngestFailure();
            Instant before = v.getUpdatedAt();
            pause();

            v.analysisRequested(4, "queued");

            assertThat(v.getAnalysisStatus()).isEqualTo(active);
            assertThat(v.getAnalysisArev()).isEqualTo(4);
            assertThat(v.getAnalysisIngestFailures()).isEqualTo(1);
            assertThat(v.getUpdatedAt()).isEqualTo(before);
        }
    }

    @Test
    void analysisRequestedWithANewArevOverwritesAFailedIngest() {
        MediaVideo v = created();
        v.applyRemoteVideoService(VideoStatus.READY, 10.0, 100L, null, "failed", 2, "INGEST_FAILED");
        v.recordIngestFailure();
        Instant before = v.getUpdatedAt();
        pause();

        v.analysisRequested(3, "queued");

        assertThat(v.getAnalysisStatus()).isEqualTo("queued");
        assertThat(v.getAnalysisArev()).isEqualTo(3);
        assertThat(v.getAnalysisError()).isNull();
        assertThat(v.getAnalysisIngestFailures()).isZero();
        assertThat(v.getUpdatedAt()).isAfter(before);
    }

    private static void pause() {
        try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Test
    void applySubtitlesStoresAndLaterOverwrites() {
        MediaVideo v = created();
        assertThat(v.getSubtitleLanguages()).isEmpty();
        assertThat(v.isStoryboard()).isFalse();
        assertThat(v.applySubtitles("es,en", true)).isTrue();
        assertThat(v.getSubtitleLanguages()).isEqualTo("es,en");
        assertThat(v.isStoryboard()).isTrue();
        assertThat(v.applySubtitles("es,en", true)).isFalse();
        assertThat(v.applySubtitles("", false)).isTrue();
        assertThat(v.getSubtitleLanguages()).isEmpty();
        assertThat(v.isStoryboard()).isFalse();
        assertThat(v.applySubtitles(null, false)).isFalse();
    }
}
