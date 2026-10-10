package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** La auditoría de publicar, restaurar y descartar vive en la transacción del servicio: si falla, todo se revierte. */
class SiteHomeAuditTransactionTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @MockitoSpyBean PlatformSettings settings;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void setUp() {
        t = fixtures.provision("audtx");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    @AfterEach
    void tearDown() { reset(settings); }

    static String hero(String title) {
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"h1\",\"type\":\"hero\",\"props\":{\"title\":{\"es\":\"" + title + "\"},\"subtitle\":{\"es\":\"s\"}}}]}";
    }

    int draftVersion() { return TenantApi.json(api.get(admin, "/api/tenant/site/home"), "$.draftVersion"); }

    void save(String title) {
        assertThat(api.put(admin, "/api/tenant/site/home/draft", "{\"expectedVersion\":" + draftVersion() + ",\"content\":" + hero(title) + "}")).hasStatusOk();
    }

    int revisions() { return TenantApi.<List<Object>>json(api.get(admin, "/api/tenant/site/home/revisions"), "$[*].id").size(); }

    void auditFails(String action) {
        doThrow(new IllegalStateException("insert de auditoría caído")).when(settings).recordAudit(any(), eq(action), any(), any());
    }

    @Test
    void aFailingAuditRollsBackThePublication() {
        save("Uno");
        auditFails("site.home.publish");
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}").getResponse().getStatus()).isGreaterThanOrEqualTo(500);
        reset(settings);
        var home = api.get(admin, "/api/tenant/site/home");
        assertThat(home).bodyJson().extractingPath("$.publishedVersion").isEqualTo(0);
        assertThat(home).bodyJson().extractingPath("$.dirty").isEqualTo(true);
        assertThat(revisions()).isZero();
        assertThat(mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange()).bodyJson().extractingPath("$.content").isNull();
    }

    @Test
    void aFailingAuditRollsBackTheRestore() {
        save("Uno");
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}")).hasStatusOk();
        String rev = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[0].id");
        save("Dos");
        int before = draftVersion();
        auditFails("site.home.restore");
        assertThat(api.post(admin, "/api/tenant/site/home/revisions/" + rev + "/restore", "").getResponse().getStatus()).isGreaterThanOrEqualTo(500);
        reset(settings);
        var home = api.get(admin, "/api/tenant/site/home");
        assertThat(home).bodyJson().extractingPath("$.draftVersion").isEqualTo(before);
        assertThat(home).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Dos");
    }

    @Test
    void aFailingAuditRollsBackTheDiscard() {
        save("Uno");
        int before = draftVersion();
        auditFails("site.home.discard");
        assertThat(api.post(admin, "/api/tenant/site/home/discard", "").getResponse().getStatus()).isGreaterThanOrEqualTo(500);
        reset(settings);
        var home = api.get(admin, "/api/tenant/site/home");
        assertThat(home).bodyJson().extractingPath("$.draftVersion").isEqualTo(before);
        assertThat(home).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Uno");
    }

    @Test
    void successfulMutationsAreAudited() {
        save("Uno");
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{}")).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/site/home/discard", "")).hasStatusOk();
        assertThat(settings.recentAudit(50)).extracting(a -> a.action()).contains("site.home.publish", "site.home.discard");
    }
}
