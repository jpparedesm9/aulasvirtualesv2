package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@Import(AssetPurposeTest.MemoryStorage.class)
class AssetPurposeTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Autowired Assets assets;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("apur"); }

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    UploadRequest material(String name, String type, long size) {
        return new UploadRequest(name, type, size, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL);
    }

    String key(UUID assetId) { return "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + assetId; }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    @Test
    void courseMaterialAcceptsOfficeDocumentsAndKeepsItsPurpose() {
        UploadTicket ticket = as(() -> assets.requestUpload(material("guia.docx", DOCX, 3), t.adminUserId()));
        storage.put(key(ticket.assetId()), DOCX, new byte[]{1, 2, 3});
        AssetView v = as(() -> assets.complete(ticket.assetId()));
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.purpose()).isEqualTo("COURSE_MATERIAL");
        assertThat(v.ownerUserId()).isEqualTo(t.adminUserId());
    }

    @Test
    void brandingStillRejectsDocuments() {
        assertThatThrownBy(() -> as(() -> assets.requestUpload(
                new UploadRequest("guia.docx", DOCX, 3, UploadRequest.Visibility.PRIVATE), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void eachPurposeHasItsOwnSizeCeiling() {
        long elevenMb = 11L * 1024 * 1024;
        assertThatThrownBy(() -> as(() -> assets.requestUpload(
                new UploadRequest("logo.png", "image/png", elevenMb, UploadRequest.Visibility.PUBLIC), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        UploadTicket ok = as(() -> assets.requestUpload(material("libro.pdf", "application/pdf", elevenMb), t.adminUserId()));
        storage.put(key(ok.assetId()), "application/pdf", new byte[(int) elevenMb]);
        assertThat(as(() -> assets.complete(ok.assetId())).status()).isEqualTo("READY");
        assertThatThrownBy(() -> as(() -> assets.requestUpload(material("enorme.pdf", "application/pdf", 2L << 30), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void courseMaterialIsAlwaysPrivate() {
        assertThatThrownBy(() -> as(() -> assets.requestUpload(new UploadRequest("g.pdf", "application/pdf", 3,
                UploadRequest.Visibility.PUBLIC, AssetPurpose.COURSE_MATERIAL), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void theGenericAssetEndpointRefusesCourseMaterial() {
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"g.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":3,\"visibility\":\"PRIVATE\",\"purpose\":\"COURSE_MATERIAL\"}"))
                .hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"l.png\",\"contentType\":\"image/png\",\"sizeBytes\":3,\"visibility\":\"PUBLIC\"}"))
                .hasStatus(201);
    }

    @Test
    void theGenericEndpointsNeverSignOrCompleteCourseMaterial() {
        UploadTicket ticket = as(() -> assets.requestUpload(material("x.svg", "image/svg+xml", 3), t.adminUserId()));
        storage.put(key(ticket.assetId()), "image/svg+xml", new byte[]{1, 2, 3});
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/" + ticket.assetId() + "/complete", "")).hasStatus(422);
        as(() -> assets.complete(ticket.assetId()));
        assertThat(api.get(admin, "/api/tenant/assets/" + ticket.assetId() + "/url")).hasStatus(422);
    }

    private UUID readyMaterial(String name, String type, int size) {
        UploadTicket ticket = as(() -> assets.requestUpload(material(name, type, size), t.adminUserId()));
        storage.put(key(ticket.assetId()), type, new byte[size]);
        as(() -> assets.complete(ticket.assetId()));
        return ticket.assetId();
    }

    @Test
    void readyBytesSumsOnlyReadyAssetsOfThatPurpose() {
        readyMaterial("a.pdf", "application/pdf", 5);
        readyMaterial("b.pdf", "application/pdf", 7);
        as(() -> assets.requestUpload(material("pendiente.pdf", "application/pdf", 100), t.adminUserId()));
        UploadTicket logo = as(() -> assets.requestUpload(new UploadRequest("l.png", "image/png", 3, UploadRequest.Visibility.PUBLIC), t.adminUserId()));
        storage.put("t/" + t.tenantId() + "/pub/" + Year.now() + "/" + logo.assetId(), "image/png", new byte[3]);
        assertThat(as(() -> assets.complete(logo.assetId())).status()).isEqualTo("READY");   // BRANDING: no cuenta
        assertThat(as(() -> assets.readyBytes(AssetPurpose.COURSE_MATERIAL))).isEqualTo(12L);
        assertThat(TenantContext.runAs(fixtures.provision("apur2").tenantId(), () -> assets.readyBytes(AssetPurpose.COURSE_MATERIAL))).isZero();
    }

    @Test
    void downloadUrlIsInlineOnlyForSafeTypes() {
        UUID pdf = readyMaterial("guia.pdf", "application/pdf", 4);
        UUID svg = readyMaterial("dibujo.svg", "image/svg+xml", 4);
        String enc = URLEncoder.encode("inline; filename=\"guia.pdf\"", StandardCharsets.UTF_8);
        assertThat(as(() -> assets.downloadUrl(pdf, true))).isEqualTo("memory://get/" + key(pdf) + "?disposition=" + enc);
        assertThat(as(() -> assets.downloadUrl(svg, true))).contains("attachment");
        assertThat(as(() -> assets.downloadUrl(pdf, false))).contains("attachment");
    }

    @Test
    void findAllReturnsTheRequestedAssets() {
        UUID a = readyMaterial("a.pdf", "application/pdf", 1);
        UUID b = readyMaterial("b.pdf", "application/pdf", 1);
        Map<UUID, AssetView> found = as(() -> assets.findAll(List.of(a, b, UUID.randomUUID())));
        assertThat(found).containsOnlyKeys(a, b);
        assertThat(as(() -> assets.findAll(List.of()))).isEmpty();
    }

    @Test
    void deleteRemovesTheRowAndThenTheObject() {
        UUID a = readyMaterial("a.pdf", "application/pdf", 2);
        as(() -> { assets.delete(a); return null; });
        assertThat(as(() -> assets.find(a))).isEmpty();
        assertThat(storage.exists(key(a))).isFalse();
    }

    UploadRequest courseVideo(String name, String type, long size) {
        return new UploadRequest(name, type, size, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_VIDEO);
    }

    @Test
    void courseVideoIsPrivateMp4OrWebmAndCappedLikeCourseMaterial() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 10), t.adminUserId()));
        assertThat(ticket.headers()).containsEntry("Content-Type", "video/mp4");
        storage.put(key(ticket.assetId()), "video/mp4", new byte[10]);
        AssetView v = as(() -> assets.complete(ticket.assetId()));
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.purpose()).isEqualTo("COURSE_VIDEO");
        assertThatThrownBy(() -> as(() -> assets.requestUpload(courseVideo("clase.mov", "video/quicktime", 10), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThatThrownBy(() -> as(() -> assets.requestUpload(new UploadRequest("c.mp4", "video/mp4", 10, UploadRequest.Visibility.PUBLIC,
                AssetPurpose.COURSE_VIDEO), t.adminUserId()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThat(as(() -> assets.maxUploadBytes(AssetPurpose.COURSE_VIDEO))).isEqualTo(as(() -> assets.maxUploadBytes(AssetPurpose.COURSE_MATERIAL)));
        assertThatThrownBy(() -> as(() -> assets.requestUpload(courseVideo("enorme.mp4", "video/mp4", (1L << 30) + 1), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void aVideoObjectWithoutContentTypeIsRejectedAndDeleted() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 10), t.adminUserId()));
        storage.put(key(ticket.assetId()), null, new byte[10]);
        assertThatThrownBy(() -> as(() -> assets.complete(ticket.assetId()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThat(storage.exists(key(ticket.assetId()))).isFalse();
    }

    @Test
    void theGenericEndpointsNeverSignOrCompleteCourseVideos() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 3), t.adminUserId()));
        storage.put(key(ticket.assetId()), "video/mp4", new byte[3]);
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"c.mp4\",\"contentType\":\"video/mp4\",\"sizeBytes\":3,\"visibility\":\"PRIVATE\",\"purpose\":\"COURSE_VIDEO\"}"))
                .hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/assets/" + ticket.assetId() + "/complete", "")).hasStatus(422);
        as(() -> assets.complete(ticket.assetId()));
        assertThat(api.get(admin, "/api/tenant/assets/" + ticket.assetId() + "/url")).hasStatus(422);
    }

    @Test
    void theStalePendingSweepLeavesVideoAssetsToTheirOwnPhase() {
        UploadTicket doc = as(() -> assets.requestUpload(material("viejo.pdf", "application/pdf", 3), t.adminUserId()));
        UploadTicket vid = as(() -> assets.requestUpload(courseVideo("viejo.mp4", "video/mp4", 3), t.adminUserId()));
        java.time.Instant future = java.time.Instant.now().plusSeconds(60);
        assertThat(as(() -> assets.deleteStalePending(future))).isEqualTo(1);
        assertThat(as(() -> assets.find(doc.assetId()))).isEmpty();
        assertThat(as(() -> assets.find(vid.assetId()))).isPresent();
    }

    @Test
    void videoDownloadUrlsAreInlineWithTheRequestedLifetime() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 4), t.adminUserId()));
        storage.put(key(ticket.assetId()), "video/mp4", new byte[4]);
        as(() -> assets.complete(ticket.assetId()));
        String enc = URLEncoder.encode("inline; filename=\"clase.mp4\"", StandardCharsets.UTF_8);
        assertThat(as(() -> assets.downloadUrl(ticket.assetId(), true, java.time.Duration.ofHours(1))))
                .isEqualTo("memory://get/" + key(ticket.assetId()) + "?disposition=" + enc);
    }

    UploadRequest forum(String name, String type, long size) {
        return new UploadRequest(name, type, size, UploadRequest.Visibility.PRIVATE, AssetPurpose.FORUM_ATTACHMENT);
    }

    @Test
    void forumAttachmentIsPrivateLimitedTypesAndCappedAtTenMebibytes() {
        long ten = 10L * 1024 * 1024;
        assertThat(as(() -> assets.maxUploadBytes(AssetPurpose.FORUM_ATTACHMENT))).isEqualTo(ten);
        UploadTicket ticket = as(() -> assets.requestUpload(forum("foto.png", "image/png", ten), t.adminUserId()));
        storage.put(key(ticket.assetId()), "image/png", new byte[(int) ten]);
        AssetView v = as(() -> assets.complete(ticket.assetId()));
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.purpose()).isEqualTo("FORUM_ATTACHMENT");
        for (UploadRequest bad : List.of(forum("grande.png", "image/png", ten + 1), forum("c.mp4", "video/mp4", 3),
                new UploadRequest("p.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.FORUM_ATTACHMENT))) {
            assertThatThrownBy(() -> as(() -> assets.requestUpload(bad, t.adminUserId())))
                    .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        }
    }

    @Test
    void assignmentSubmissionIsPrivateAndCappedAtTwentyFiveMebibytes() {
        long cap = 25L * 1024 * 1024;
        assertThat(as(() -> assets.maxUploadBytes(AssetPurpose.ASSIGNMENT_SUBMISSION))).isEqualTo(cap);
        UploadTicket ticket = as(() -> assets.requestUpload(
                new UploadRequest("t.pdf", "application/pdf", 3, UploadRequest.Visibility.PRIVATE, AssetPurpose.ASSIGNMENT_SUBMISSION), t.adminUserId()));
        storage.put(key(ticket.assetId()), "application/pdf", new byte[3]);
        assertThat(as(() -> assets.complete(ticket.assetId())).purpose()).isEqualTo("ASSIGNMENT_SUBMISSION");
        for (UploadRequest bad : List.of(
                new UploadRequest("g.pdf", "application/pdf", cap + 1, UploadRequest.Visibility.PRIVATE, AssetPurpose.ASSIGNMENT_SUBMISSION),
                new UploadRequest("c.mp4", "video/mp4", 3, UploadRequest.Visibility.PRIVATE, AssetPurpose.ASSIGNMENT_SUBMISSION),
                new UploadRequest("p.pdf", "application/pdf", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.ASSIGNMENT_SUBMISSION))) {
            assertThatThrownBy(() -> as(() -> assets.requestUpload(bad, t.adminUserId())))
                    .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        }
    }

    @Test
    void theGenericEndpointsNeverSignOrCompleteForumAttachments() {
        UploadTicket ticket = as(() -> assets.requestUpload(forum("f.png", "image/png", 3), t.adminUserId()));
        storage.put(key(ticket.assetId()), "image/png", new byte[3]);
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"f.png\",\"contentType\":\"image/png\",\"sizeBytes\":3,\"visibility\":\"PRIVATE\",\"purpose\":\"FORUM_ATTACHMENT\"}"))
                .hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/assets/" + ticket.assetId() + "/complete", "")).hasStatus(422);
    }
}
