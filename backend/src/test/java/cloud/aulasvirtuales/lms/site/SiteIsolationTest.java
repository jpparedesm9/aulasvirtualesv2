package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Dos instituciones: nada de la portada, el historial, las imágenes ni el mantenimiento de A es visible o usable desde B. */
@Import(SiteIsolationTest.MemoryStorage.class)
class SiteIsolationTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String SECRET = "SecretoDeA";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;

    TestFixtures.ProvisionedTenant a, b;
    TenantApi apiA, apiB;
    String adminA, adminB, imageA, revisionA;

    static String doc(String title, String assetId) {
        String image = assetId == null ? "" : ",{\"id\":\"i1\",\"type\":\"image\",\"props\":{\"image\":{\"assetId\":\"" + assetId + "\",\"alt\":{\"es\":\"Foto\"}}}}";
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"h1\",\"type\":\"hero\",\"props\":{\"title\":{\"es\":\"" + title + "\"},\"subtitle\":{\"es\":\"s\"}}}" + image + "]}";
    }

    @BeforeEach
    void setUp() {
        a = fixtures.provision("isoa");
        b = fixtures.provision("isob");
        apiA = new TenantApi(mvc, a.host());
        apiB = new TenantApi(mvc, b.host());
        adminA = apiA.login(a.adminEmail(), a.adminPassword());
        adminB = apiB.login(b.adminEmail(), b.adminPassword());

        var ticket = apiA.post(adminA, "/api/tenant/site/images", "{\"filename\":\"f.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}");
        imageA = TenantApi.json(ticket, "$.assetId");
        storage.put("t/" + a.tenantId() + "/pub/" + Year.now() + "/" + imageA, "image/png", new byte[]{1, 2, 3});
        assertThat(apiA.post(adminA, "/api/tenant/site/images/" + imageA + "/complete", "")).hasStatusOk();
        assertThat(apiA.put(adminA, "/api/tenant/site/home/draft", "{\"expectedVersion\":1,\"content\":" + doc(SECRET, imageA) + "}")).hasStatusOk();
        assertThat(apiA.post(adminA, "/api/tenant/site/home/publish", "{\"note\":\"nota-de-A\"}")).hasStatusOk();
        assertThat(apiA.put(adminA, "/api/tenant/site/home/draft", "{\"expectedVersion\":2,\"content\":" + doc("BorradorDeA", imageA) + "}")).hasStatusOk();
        assertThat(apiA.put(adminA, "/api/tenant/site/maintenance", "{\"enabled\":true,\"title\":{\"es\":\"MantenimientoDeA\"},\"message\":{\"es\":\"m\"},"
                + "\"startsAt\":null,\"endsAt\":null,\"showEndsAt\":false}")).hasStatusOk();
        revisionA = TenantApi.json(apiA.get(adminA, "/api/tenant/site/home/revisions"), "$[0].id");
    }

    String text(org.springframework.test.web.servlet.assertj.MvcTestResult r) {
        return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    void assertNothingOfA(org.springframework.test.web.servlet.assertj.MvcTestResult r) {
        String s = text(r);
        for (String leak : new String[]{SECRET, "BorradorDeA", "nota-de-A", "MantenimientoDeA", imageA, revisionA, a.tenantId().toString()}) {
            assertThat(s).doesNotContain(leak);
        }
    }

    @Test
    void tenantBReadsNeverExposeTenantAData() {
        for (String uri : new String[]{"/api/tenant/site/home", "/api/tenant/site/home/revisions", "/api/tenant/site/maintenance"}) {
            var r = apiB.get(adminB, uri);
            assertThat(r).hasStatusOk();
            assertNothingOfA(r);
        }
        var home = apiB.get(adminB, "/api/tenant/site/home");
        assertThat(home).bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();
        assertThat(home).bodyJson().extractingPath("$.publishedVersion").isEqualTo(0);
        assertThat(apiB.get(adminB, "/api/tenant/site/home/revisions")).bodyJson().extractingPath("$").asList().isEmpty();
        assertThat(apiB.get(adminB, "/api/tenant/site/maintenance")).bodyJson().extractingPath("$.enabled").isEqualTo(false);
    }

    @Test
    void publicEndpointsOfBNeverExposeTenantAData() {
        var home = mvc.get().uri("/api/public/site/home").header("Host", b.host()).exchange();
        assertThat(home).hasStatusOk();
        assertNothingOfA(home);
        assertThat(home).bodyJson().extractingPath("$.content").isNull();
        assertThat(home).bodyJson().extractingPath("$.assets").asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).isEmpty();
        var maint = mvc.get().uri("/api/public/site/maintenance").header("Host", b.host()).exchange();
        assertThat(maint).hasStatusOk();
        assertNothingOfA(maint);
        assertThat(maint).bodyJson().extractingPath("$.active").isEqualTo(false);
        // y A sí ve lo suyo (el aislamiento no es un vacío general)
        assertThat(mvc.get().uri("/api/public/site/maintenance").header("Host", a.host()).exchange()).bodyJson().extractingPath("$.active").isEqualTo(true);
    }

    @Test
    void idsOfTenantACannotBeUsedFromTenantB() {
        // revisión de A: ni se lee ni se restaura desde B
        assertThat(apiB.get(adminB, "/api/tenant/site/home/revisions/" + revisionA)).hasStatus(404);
        assertThat(apiB.post(adminB, "/api/tenant/site/home/revisions/" + revisionA + "/restore", "")).hasStatus(404);
        assertThat(apiB.get(adminB, "/api/tenant/site/home")).bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();

        // imagen de A: no se puede completar ni referenciar en el borrador de B
        assertThat(apiB.post(adminB, "/api/tenant/site/images/" + imageA + "/complete", "")).hasStatus(422);
        var save = apiB.put(adminB, "/api/tenant/site/home/draft", "{\"expectedVersion\":1,\"content\":" + doc("x", imageA) + "}");
        assertThat(save).hasStatus(422);
        assertThat(apiB.get(adminB, "/api/tenant/site/home")).bodyJson().extractingPath("$.draftVersion").isEqualTo(1);
        // ids inexistentes también dan 404/422 sin filtrar nada
        assertThat(apiB.get(adminB, "/api/tenant/site/home/revisions/" + UUID.randomUUID())).hasStatus(404);

        // nada cambió en A
        assertThat(apiA.get(adminA, "/api/tenant/site/home")).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("BorradorDeA");
        assertThat(apiA.get(adminA, "/api/tenant/site/home/revisions/" + revisionA)).hasStatusOk();
    }

    @Test
    void tenantBAdminTokenIsRejectedOnTenantAHost() {
        assertThat(apiA.get(adminB, "/api/tenant/site/home").getResponse().getStatus()).isIn(401, 403);
        assertThat(apiA.get(adminB, "/api/tenant/site/maintenance").getResponse().getStatus()).isIn(401, 403);
    }
}
