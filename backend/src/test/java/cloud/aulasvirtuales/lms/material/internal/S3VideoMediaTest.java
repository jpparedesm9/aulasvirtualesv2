package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/** API de media para vídeos subidos a S3 (ADR-0028): registro, READY al completar, uso de vídeo combinado y abandonados. */
@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class S3VideoMediaTest extends MaterialFlowSupport {

    @Autowired Videos videos;
    @Autowired Assets assets;
    @Autowired ApplicationEvents events;

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    UUID videoAsset(long size) {
        return as(() -> assets.requestUpload(new UploadRequest("clase.mp4", "video/mp4", size, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.COURSE_VIDEO), t.adminUserId())).assetId();
    }

    @Test
    void registersAPendingS3VideoThatPointsToItsAsset() {
        UUID asset = videoAsset(10);
        VideoView v = as(() -> videos.registerS3(asset, "Clase 1", 10, t.adminUserId()));
        assertThat(v.provider()).isEqualTo(MediaProvider.S3);
        assertThat(v.status()).isEqualTo(VideoStatus.CREATED);
        assertThat(v.assetId()).isEqualTo(asset);
        assertThat(v.externalId()).isEqualTo(asset.toString());
        assertThat(v.embedUrl()).isNull();
    }

    @Test
    void markingReadyStoresTheRealSizeAndAnnouncesItOnce() {
        UUID asset = videoAsset(10);
        UUID id = as(() -> videos.registerS3(asset, "Clase", 10, t.adminUserId())).id();
        VideoView ready = as(() -> videos.markS3Ready(id, 10, null));
        assertThat(ready.status()).isEqualTo(VideoStatus.READY);
        assertThat(ready.sizeBytes()).isEqualTo(10L);
        as(() -> videos.markS3Ready(id, 10, null));                                       // doble «completar»: sin segundo aviso
        assertThat(events.stream(VideoStatusChanged.class).filter(e -> e.videoId().equals(id))).hasSize(1);
        UUID yt = UUID.fromString((String) itemVideo(youtube(section("YT"), "https://youtu.be/dQw4w9WgXcQ"), "videoId"));
        assertThatThrownBy(() -> as(() -> videos.markS3Ready(yt, 10, null)))
                .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> as(() -> videos.playbackUrl(id)))
                .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void videoUsageCountsReadyAndRecentPendingS3VideosButNotStaleOnes() {
        UUID a1 = videoAsset(300);
        UUID ready = as(() -> videos.registerS3(a1, "Lista", 300, t.adminUserId())).id();
        as(() -> videos.markS3Ready(ready, 300, null));
        UUID a2 = videoAsset(100);
        as(() -> videos.registerS3(a2, "Subiendo", 100, t.adminUserId()));
        UUID a3 = videoAsset(5000);
        UUID stale = as(() -> videos.registerS3(a3, "Abandonada", 5000, t.adminUserId())).id();
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET created_at = now() - interval '25 hours' WHERE id = ?", stale));
        assertThat(as(() -> videos.videoBytesInUse())).isEqualTo(400L);
        assertThat(as(() -> videos.staleS3Uploads(Instant.now().minusSeconds(24 * 3600)))).containsExactly(stale);
    }
}
