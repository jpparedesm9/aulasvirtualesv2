package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class AssetStreamUrlTest {

    static final String KEY = "t/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002";
    final UUID id = UUID.fromString("00000000-0000-0000-0000-000000000002");
    final AssetRepository repo = mock(AssetRepository.class);
    final ObjectStorage storage = mock(ObjectStorage.class);

    AssetService service(EdgeDeliveryProperties edge) {
        when(storage.presignGet(anyString(), any(), anyString())).thenAnswer(inv -> "presigned://" + inv.getArgument(0) + "?" + inv.getArgument(2));
        return new AssetService(repo, storage, mock(StorageConfigProvider.class), new MaterialUploadProperties(1L), new ForumUploadProperties(1L),
                new AssignmentUploadProperties(1L), edge, mock(PlatformTransactionManager.class));
    }

    Asset asset(AssetPurpose purpose, boolean ready) {
        Asset a = new Asset(id, KEY, "video/mp4", 10, "clase.mp4", Asset.Visibility.PRIVATE, UUID.randomUUID(), purpose);
        if (ready) a.markReady(10, "etag");
        when(repo.findById(eq(id))).thenReturn(Optional.of(a));
        return a;
    }

    @Test
    void fallsBackToPresignedInlineWhenEdgeIsOff() {
        asset(AssetPurpose.COURSE_VIDEO, true);
        assertThat(service(new EdgeDeliveryProperties("", "", null)).streamUrl(id, Duration.ofHours(1)))
                .isEqualTo("presigned://" + KEY + "?inline; filename=\"clase.mp4\"");
    }

    @Test
    void signsAnEdgeUrlWhenEdgeIsOn() {
        asset(AssetPurpose.COURSE_VIDEO, true);
        String url = service(new EdgeDeliveryProperties("https://media.test", "test-signing-key", null)).streamUrl(id, Duration.ofHours(1));
        assertThat(url).startsWith("https://media.test/v/" + KEY + "?exp=");
        long exp = Long.parseLong(url.replaceAll(".*exp=(\\d+).*", "$1"));
        long now = Instant.now().getEpochSecond();
        assertThat(exp).isBetween(now + 3600 - 5, now + 3600 + 5);
        assertThat(url).endsWith("&sig=" + EdgeUrlSigner.sign("test-signing-key", KEY, exp));
    }

    @Test
    void rejectsNonVideoAssets() {
        asset(AssetPurpose.COURSE_MATERIAL, true);
        assertThatThrownBy(() -> service(new EdgeDeliveryProperties("https://media.test", "k", null)).streamUrl(id, Duration.ofHours(1)))
                .isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void rejectsPendingAssets() {
        asset(AssetPurpose.COURSE_VIDEO, false);
        assertThatThrownBy(() -> service(new EdgeDeliveryProperties("https://media.test", "k", null)).streamUrl(id, Duration.ofHours(1)))
                .isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void edgeDeliveryActiveFollowsTheProperties() {
        assertThat(service(new EdgeDeliveryProperties("https://media.test", "k", null)).edgeDeliveryActive()).isTrue();
        assertThat(service(new EdgeDeliveryProperties("", "", null)).edgeDeliveryActive()).isFalse();
    }
}
