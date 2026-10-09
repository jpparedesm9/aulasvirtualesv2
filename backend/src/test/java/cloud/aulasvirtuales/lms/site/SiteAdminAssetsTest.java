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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** URLs de las imágenes en la vista de administración de la portada (borrador y publicado). */
@Import(SiteAdminAssetsTest.MemoryStorage.class)
class SiteAdminAssetsTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Assets assets;
    @Autowired InMemoryObjectStorage storage;
    @Autowired JdbcTemplate jdbc;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void setUp() {
        t = fixtures.provision("sadm");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    static String image(String assetId) {
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"i1\",\"type\":\"image\",\"props\":{\"image\":{\"assetId\":\"" + assetId + "\",\"alt\":{\"es\":\"Foto\"}}}}]}";
    }

    String key(UUID tenantId, UUID assetId) { return "t/" + tenantId + "/pub/" + Year.now() + "/" + assetId; }

    String url(UUID assetId) { return "memory://public/" + key(t.tenantId(), assetId); }

    <T> T as(UUID tenantId, Supplier<T> action) { return TenantContext.runAs(tenantId, action); }

    String readyImage() {
        var r = api.post(admin, "/api/tenant/site/images", "{\"filename\":\"f.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}");
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.assetId");
        storage.put(key(t.tenantId(), UUID.fromString(id)), "image/png", new byte[]{1, 2, 3});
        assertThat(api.post(admin, "/api/tenant/site/images/" + id + "/complete", "")).hasStatusOk();
        return id;
    }

    MvcTestResult save(String content) {
        int v = TenantApi.json(api.get(admin, "/api/tenant/site/home"), "$.draftVersion");
        return api.put(admin, "/api/tenant/site/home/draft", "{\"expectedVersion\":" + v + ",\"content\":" + content + "}");
    }

    MvcTestResult home() { return api.get(admin, "/api/tenant/site/home"); }

    @Test
    void completeReturnsThePublicUrlAlongsideTheAssetFields() {
        var r = api.post(admin, "/api/tenant/site/images", "{\"filename\":\"f.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}");
        String id = TenantApi.json(r, "$.assetId");
        storage.put(key(t.tenantId(), UUID.fromString(id)), "image/png", new byte[]{1, 2, 3});
        var c = api.post(admin, "/api/tenant/site/images/" + id + "/complete", "");
        assertThat(c).hasStatusOk();
        assertThat(c).bodyJson().extractingPath("$.status").isEqualTo("READY");
        assertThat(c).bodyJson().extractingPath("$.id").isEqualTo(id);
        assertThat(c).bodyJson().extractingPath("$.url").isEqualTo(url(UUID.fromString(id)));
    }

    @Test
    void tenantWithoutImagesGetsEmptyAssets() {
        assertThat(home()).hasStatusOk();
        assertThat(home()).bodyJson().extractingPath("$.assets").asMap().isEmpty();
    }

    @Test
    void draftedButUnpublishedImageIsListed() {
        String id = readyImage();
        assertThat(save(image(id))).hasStatusOk();
        var h = home();
        assertThat(h).hasStatusOk();
        assertThat(h).bodyJson().extractingPath("$.assets." + id).isEqualTo(url(UUID.fromString(id)));
        assertThat(h).bodyJson().extractingPath("$.publishedVersion").isEqualTo(0);
    }

    @Test
    void imageOnlyInThePublishedContentIsStillListed() {
        String id = readyImage();
        assertThat(save(image(id))).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}")).hasStatusOk();
        assertThat(save("{\"schemaVersion\":1,\"blocks\":[]}")).hasStatusOk();
        assertThat(home()).bodyJson().extractingPath("$.assets." + id).isEqualTo(url(UUID.fromString(id)));
    }

    @Test
    void publishDiscardAndRestoreReturnTheAssetsToo() {
        String id = readyImage();
        assertThat(save(image(id))).hasStatusOk();
        var p = api.post(admin, "/api/tenant/site/home/publish", "{}");
        assertThat(p).bodyJson().extractingPath("$.assets." + id).isEqualTo(url(UUID.fromString(id)));
        assertThat(save("{\"schemaVersion\":1,\"blocks\":[]}")).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/site/home/discard", "")).bodyJson().extractingPath("$.assets." + id).isEqualTo(url(UUID.fromString(id)));
        String rev = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[0].id");
        assertThat(api.post(admin, "/api/tenant/site/home/revisions/" + rev + "/restore", ""))
                .bodyJson().extractingPath("$.assets." + id).isEqualTo(url(UUID.fromString(id)));
    }

    @Test
    void deletedUnknownAndForeignIdsAreOmittedWithoutError() {
        String good = readyImage();
        String deleted = readyImage();
        TestFixtures.ProvisionedTenant other = fixtures.provision("sadmo");
        UploadTicket foreign = as(other.tenantId(), () -> assets.requestUpload(
                new UploadRequest("f.png", "image/png", 3, UploadRequest.Visibility.PUBLIC, AssetPurpose.SITE_IMAGE), other.adminUserId()));
        storage.put(key(other.tenantId(), foreign.assetId()), "image/png", new byte[]{1, 2, 3});
        as(other.tenantId(), () -> assets.complete(foreign.assetId()));

        String doc = "{\"schemaVersion\":1,\"blocks\":["
                + imageBlock("a", good) + "," + imageBlock("b", deleted) + "," + imageBlock("c", UUID.randomUUID().toString()) + ","
                + imageBlock("d", foreign.assetId().toString()) + "]}";
        // Los ids desconocidos/ajenos no pasan la validación al guardar: se inyectan directo en la fila para simular datos viejos.
        assertThat(save(image(good))).hasStatusOk();
        as(t.tenantId(), () -> {
            jdbc.update("update site_home set draft = ?::jsonb where tenant_id = ?", doc, t.tenantId());
            return null;
        });
        as(t.tenantId(), () -> { assets.delete(UUID.fromString(deleted)); return null; });

        var h = home();
        assertThat(h).hasStatusOk();
        assertThat(h).bodyJson().extractingPath("$.assets").asMap().containsOnlyKeys(good);
        assertThat(h).bodyJson().extractingPath("$.assets." + good).isEqualTo(url(UUID.fromString(good)));
    }

    static String imageBlock(String blockId, String assetId) {
        return "{\"id\":\"" + blockId + "\",\"type\":\"image\",\"props\":{\"image\":{\"assetId\":\"" + assetId + "\",\"alt\":{\"es\":\"F\"}}}}";
    }

    @Test
    void withoutTheCapabilityHomeIsForbidden() {
        api.createUser(admin, "alumna");
        String student = api.login("alumna", "ClaveUser123");
        assertThat(api.get(student, "/api/tenant/site/home")).hasStatus(403);
    }
}
