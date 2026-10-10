package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Year;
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
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Subida de imágenes de la portada y comprobación de los assets referenciados (spec §3 y §5, Review Focus 5). */
@Import(SiteImageFlowTest.MemoryStorage.class)
class SiteImageFlowTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Assets assets;
    @Autowired InMemoryObjectStorage storage;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void setUp() {
        t = fixtures.provision("simg");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    static String image(String assetId) {
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"i1\",\"type\":\"image\",\"props\":{\"image\":{\"assetId\":\"" + assetId + "\",\"alt\":{\"es\":\"Foto\"}}}}]}";
    }

    MvcTestResult ticket(String filename, String type, long size) {
        return api.post(admin, "/api/tenant/site/images", "{\"filename\":\"" + filename + "\",\"contentType\":\"" + type + "\",\"sizeBytes\":" + size + "}");
    }

    MvcTestResult save(String content) {
        int v = TenantApi.json(api.get(admin, "/api/tenant/site/home"), "$.draftVersion");
        return api.put(admin, "/api/tenant/site/home/draft", "{\"expectedVersion\":" + v + ",\"content\":" + content + "}");
    }

    String key(UUID tenantId, UUID assetId) { return "t/" + tenantId + "/pub/" + Year.now() + "/" + assetId; }

    /** Sube una imagen por los endpoints de la portada y la deja READY. */
    String readyImage() {
        var r = ticket("foto.png", "image/png", 3);
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.assetId");
        storage.put(key(t.tenantId(), UUID.fromString(id)), "image/png", new byte[]{1, 2, 3});
        var c = api.post(admin, "/api/tenant/site/images/" + id + "/complete", "");
        assertThat(c).hasStatusOk();
        assertThat(c).bodyJson().extractingPath("$.status").isEqualTo("READY");
        assertThat(c).bodyJson().extractingPath("$.purpose").isEqualTo("SITE_IMAGE");
        assertThat(c).bodyJson().extractingPath("$.visibility").isEqualTo("PUBLIC");
        return id;
    }

    <T> T as(UUID tenantId, Supplier<T> action) { return TenantContext.runAs(tenantId, action); }

    @Test
    void ticketForAPngIsIssuedAsPublicSiteImage() {
        var r = ticket("foto.png", "image/png", 3);
        assertThat(r).hasStatus(201);
        assertThat(r).bodyJson().extractingPath("$.uploadUrl").isNotNull();
        UUID id = UUID.fromString(TenantApi.json(r, "$.assetId"));
        var view = as(t.tenantId(), () -> assets.find(id)).orElseThrow();
        assertThat(view.purpose()).isEqualTo("SITE_IMAGE");
        assertThat(view.visibility()).isEqualTo("PUBLIC");
        assertThat(view.ownerUserId()).isEqualTo(t.adminUserId());
    }

    @Test
    void ticketRejectsNonImagesAndOversizedImages() {
        assertThat(ticket("a.pdf", "application/pdf", 3)).hasStatus(422);
        assertThat(ticket("a.svg", "image/svg+xml", 3)).hasStatus(422);
        assertThat(ticket("big.png", "image/png", 6L * 1024 * 1024)).hasStatus(422);
    }

    @Test
    void ticketAcceptsEveryAllowedImageTypeAndExactlyFiveMb() {
        for (String type : new String[]{"image/jpeg", "image/webp", "image/avif", "image/png"}) {
            assertThat(ticket("a.img", type, 3)).hasStatus(201);
        }
        assertThat(ticket("max.png", "image/png", 5L * 1024 * 1024)).hasStatus(201);
        assertThat(ticket("over.png", "image/png", 5L * 1024 * 1024 + 1)).hasStatus(422);
        String exactly101 = "image/" + "x".repeat(95);
        assertThat(exactly101).hasSize(101);
        assertThat(ticket("long.png", exactly101, 3)).hasStatus(422);
    }

    @Test
    void siteEndpointsRequireTheCapability() {
        var r = mvc.post().uri("/api/tenant/site/images").header("Host", t.host()).contentType("application/json")
                .content("{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}").exchange();
        assertThat(r).hasStatus(401);
        api.createUser(admin, "alumna");
        String student = api.login("alumna", "ClaveUser123");
        assertThat(api.post(student, "/api/tenant/site/images", "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}")).hasStatus(403);
    }

    @Test
    void completingAnAssetOfAnotherPurposeOrTenantIsRejected() {
        UploadTicket branding = as(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("l.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.BRANDING), t.adminUserId()));
        storage.put(key(t.tenantId(), branding.assetId()), "image/png", new byte[]{1, 2, 3});
        assertThat(api.post(admin, "/api/tenant/site/images/" + branding.assetId() + "/complete", "")).hasStatus(422);

        UploadTicket material = as(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("g.pdf", "application/pdf", 3, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL), t.adminUserId()));
        storage.put("t/" + t.tenantId() + "/prv/" + Year.now() + "/" + material.assetId(), "application/pdf", new byte[]{1, 2, 3});
        assertThat(api.post(admin, "/api/tenant/site/images/" + material.assetId() + "/complete", "")).hasStatus(422);

        TestFixtures.ProvisionedTenant other = fixtures.provision("simgo");
        UploadTicket foreign = as(other.tenantId(), () -> assets.requestUpload(
                new UploadRequest("f.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.SITE_IMAGE), other.adminUserId()));
        storage.put(key(other.tenantId(), foreign.assetId()), "image/png", new byte[]{1, 2, 3});
        assertThat(api.post(admin, "/api/tenant/site/images/" + foreign.assetId() + "/complete", "")).hasStatus(422);

        assertThat(api.post(admin, "/api/tenant/site/images/" + UUID.randomUUID() + "/complete", "")).hasStatus(422);
    }

    @Test
    void draftRejectsAssetsFromAnotherTenantPendingOrMissing() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("simgx");
        UploadTicket foreign = as(other.tenantId(), () -> assets.requestUpload(
                new UploadRequest("f.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.SITE_IMAGE), other.adminUserId()));
        storage.put(key(other.tenantId(), foreign.assetId()), "image/png", new byte[]{1, 2, 3});
        as(other.tenantId(), () -> assets.complete(foreign.assetId()));
        assertThat(save(image(foreign.assetId().toString()))).hasStatus(422);

        String pending = TenantApi.json(ticket("p.png", "image/png", 3), "$.assetId");
        assertThat(save(image(pending))).hasStatus(422);

        assertThat(save(image(UUID.randomUUID().toString()))).hasStatus(422);
    }

    @Test
    void draftRejectsAReadyAssetOfAnotherPurpose() {
        UploadTicket branding = as(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("l.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.BRANDING), t.adminUserId()));
        storage.put(key(t.tenantId(), branding.assetId()), "image/png", new byte[]{1, 2, 3});
        as(t.tenantId(), () -> assets.complete(branding.assetId()));
        assertThat(save(image(branding.assetId().toString()))).hasStatus(422);
    }

    @Test
    void readyImageIsAcceptedPublishedAndExposedByThePublicHome() {
        String id = readyImage();
        assertThat(save(image(id))).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}")).hasStatusOk();
        var pub = mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange();
        assertThat(pub).hasStatusOk();
        assertThat(pub).bodyJson().extractingPath("$.assets." + id).isEqualTo("memory://public/" + key(t.tenantId(), UUID.fromString(id)));
    }

    @Test
    void publishRechecksAssetsDeletedAfterSaving() {
        String id = readyImage();
        assertThat(save(image(id))).hasStatusOk();
        as(t.tenantId(), () -> { assets.delete(UUID.fromString(id)); return null; });
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}")).hasStatus(422);
    }

    // ------------------------------------------------------------------ resolución de assets en la portada pública

    @Autowired org.springframework.core.env.Environment env;

    private void forcePublished(String json) {
        var owner = new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")));
        // como si el activo hubiera cambiado de estado después de publicar (la validación solo corre al guardar y publicar)
        owner.update("UPDATE site_home SET published = ?::jsonb WHERE tenant_id = ?", json, t.tenantId());
    }

    private String publishWithReadyImage() {
        String id = readyImage();
        assertThat(save(image(id))).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}")).hasStatusOk();
        return id;
    }

    private Object publicAssets() {
        var pub = mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange();
        assertThat(pub).hasStatusOk();
        return TenantApi.json(pub, "$.assets");
    }

    @Test
    void publicHomeOmitsPendingAssets() {
        publishWithReadyImage();
        String pending = TenantApi.json(ticket("p.png", "image/png", 3), "$.assetId");        // sigue PENDING
        forcePublished(image(pending));
        assertThat((java.util.Map<?, ?>) publicAssets()).isEmpty();
    }

    @Test
    void publicHomeOmitsReadyAssetsOfAnotherPurpose() {
        publishWithReadyImage();
        UploadTicket branding = as(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("l.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.BRANDING), t.adminUserId()));
        storage.put(key(t.tenantId(), branding.assetId()), "image/png", new byte[]{1, 2, 3});
        as(t.tenantId(), () -> assets.complete(branding.assetId()));
        forcePublished(image(branding.assetId().toString()));
        assertThat((java.util.Map<?, ?>) publicAssets()).isEmpty();
    }

    @Test
    void publicHomeIgnoresAnInvalidAssetUuidWithoutFailing() {
        publishWithReadyImage();
        forcePublished(image("no-es-un-uuid"));
        assertThat((java.util.Map<?, ?>) publicAssets()).isEmpty();
    }

    @Test
    void publicHomeResolvesAnAssetReferencedOnlyByThePublishedContent() {
        String id = publishWithReadyImage();
        assertThat(save("{\"schemaVersion\":1,\"blocks\":[]}")).hasStatusOk();            // el borrador ya no la referencia
        var admin = api.get(this.admin, "/api/tenant/site/home");
        assertThat(admin).bodyJson().extractingPath("$.assets." + id).isEqualTo("memory://public/" + key(t.tenantId(), UUID.fromString(id)));
        var pub = mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange();
        assertThat(pub).bodyJson().extractingPath("$.assets." + id).isEqualTo("memory://public/" + key(t.tenantId(), UUID.fromString(id)));
    }

    /** Las subidas abandonadas de la portada las barre la limpieza general de PENDING (no hay un barrido propio de SITE_IMAGE). */
    @Test
    void theGeneralStalePendingSweepRemovesAbandonedSiteImagesButNotReadyOnes() {
        String ready = readyImage();
        UUID pending = UUID.fromString(TenantApi.json(ticket("a.png", "image/png", 3), "$.assetId"));
        int removed = as(t.tenantId(), () -> assets.deleteStalePending(java.time.Instant.now().plusSeconds(3600)));
        assertThat(removed).isEqualTo(1);
        assertThat(as(t.tenantId(), () -> assets.find(pending))).isEmpty();
        assertThat(as(t.tenantId(), () -> assets.find(UUID.fromString(ready)))).isPresent();
    }
}
