package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Borrador, publicación, historial y portada pública (spec §5). */
class SiteHomeFlowTest extends AbstractIntegrationTest {

    static final String EMPTY = "{\"schemaVersion\":1,\"blocks\":[]}";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired JdbcTemplate appJdbc;
    @Autowired org.springframework.core.env.Environment env;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void setUp() {
        t = fixtures.provision("home");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    static String hero(String title) {
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"h1\",\"type\":\"hero\",\"props\":{\"title\":{\"es\":\"" + title + "\"},\"subtitle\":{\"es\":\"s\"}}}]}";
    }

    static String featured(String... courseIds) {
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"fc\",\"type\":\"featuredCourses\",\"props\":{\"courseIds\":[\""
                + String.join("\",\"", courseIds) + "\"]}}]}";
    }

    MvcTestResult save(int expected, String content) {
        return api.put(admin, "/api/tenant/site/home/draft", "{\"expectedVersion\":" + expected + ",\"content\":" + content + "}");
    }

    int draftVersion() { return TenantApi.json(api.get(admin, "/api/tenant/site/home"), "$.draftVersion"); }

    MvcTestResult publish() { return api.post(admin, "/api/tenant/site/home/publish", "{}"); }

    MvcTestResult publicHome(String host) { return mvc.get().uri("/api/public/site/home").header("Host", host).exchange(); }

    String course(String shortName) {
        return TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"" + shortName + "\",\"fullName\":\"Curso " + shortName
                + "\",\"summary\":\"Resumen " + shortName + "\"}"), "$.id");
    }

    @Test
    void withoutRowTheDraftIsEmptyAndThePublicHomeHasNoContent() {
        var r = api.get(admin, "/api/tenant/site/home");
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.draft.schemaVersion").isEqualTo(1);
        assertThat(r).bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();
        assertThat(r).bodyJson().extractingPath("$.draftVersion").isEqualTo(1);
        assertThat(r).bodyJson().extractingPath("$.publishedVersion").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.dirty").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.showToSignedIn").isEqualTo(false);

        var pub = publicHome(t.host());
        assertThat(pub).hasStatusOk();
        assertThat(pub.getResponse().getHeader("Cache-Control")).contains("public").contains("max-age=30");
        assertThat(pub).bodyJson().extractingPath("$.content").isNull();
        assertThat(pub).bodyJson().extractingPath("$.version").isEqualTo(0);
        assertThat(pub).bodyJson().extractingPath("$.courses").asList().isEmpty();
        assertThat(pub).bodyJson().extractingPath("$.assets").asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).isEmpty();
    }

    @Test
    void savingTheDraftBumpsTheVersionAndIsReadBack() {
        var r = save(1, hero("Hola"));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.draftVersion").isEqualTo(2);
        var g = api.get(admin, "/api/tenant/site/home");
        assertThat(g).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Hola");
        assertThat(g).bodyJson().extractingPath("$.dirty").isEqualTo(true);
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.content").isNull();    // el borrador no es público
    }

    @Test
    void twoSavesWithTheSameExpectedVersionConflict() {
        assertThat(save(1, hero("Primero"))).hasStatusOk();
        var second = save(1, hero("Segundo"));
        assertThat(second).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VERSION_CONFLICT");
        assertThat(api.get(admin, "/api/tenant/site/home")).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Primero");
    }

    @Test
    void hostileOrInvalidContentIsRejectedWith422AndNothingIsStored() {
        String hostile = "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"h1\",\"type\":\"hero\",\"props\":{\"title\":{\"es\":\"x\"},\"subtitle\":{\"es\":\"s\"},"
                + "\"primaryButton\":{\"label\":{\"es\":\"Ir\"},\"href\":\"javascript:alert(1)\"}}}]}";
        assertThat(save(1, hostile)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(save(1, "{\"schemaVersion\":2,\"blocks\":[]}")).hasStatus(422);
        assertThat(save(1, featured("00000000-0000-4000-8000-000000000001"))).hasStatus(422);   // curso inexistente
        assertThat(draftVersion()).isEqualTo(1);
    }

    @Test
    void publishingMakesTheContentPublicByHostWithoutAuthentication() {
        assertThat(save(1, hero("Bienvenidos"))).hasStatusOk();
        var p = api.post(admin, "/api/tenant/site/home/publish", "{\"note\":\"v1\"}");
        assertThat(p).hasStatusOk();
        assertThat(p).bodyJson().extractingPath("$.publishedVersion").isEqualTo(2);
        assertThat(p).bodyJson().extractingPath("$.dirty").isEqualTo(false);

        var pub = publicHome(t.host());
        assertThat(pub).hasStatusOk();
        assertThat(pub).bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Bienvenidos");
        assertThat(pub).bodyJson().extractingPath("$.version").isEqualTo(2);
        assertThat(pub).bodyJson().extractingPath("$.showToSignedIn").isEqualTo(false);

        assertThat(api.put(admin, "/api/tenant/site/home/settings", "{\"showToSignedIn\":true}")).hasStatusOk();
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.showToSignedIn").isEqualTo(true);
    }

    @Test
    void editingTheDraftAfterPublishingDoesNotChangeThePublicHome() {
        assertThat(save(1, hero("Publicado"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(save(2, hero("Borrador nuevo"))).hasStatusOk();
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Publicado");
        assertThat(api.get(admin, "/api/tenant/site/home")).bodyJson().extractingPath("$.dirty").isEqualTo(true);
    }

    @Test
    void publishingTwentyTwoTimesKeepsTheNewestTwentyRevisions() {
        for (int i = 1; i <= 22; i++) {
            assertThat(save(draftVersion(), hero("Versión " + i))).hasStatusOk();
            assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"note\":\"n" + i + "\"}")).hasStatusOk();
        }
        var list = api.get(admin, "/api/tenant/site/home/revisions");
        assertThat(list).hasStatusOk();
        List<Object> notes = TenantApi.json(list, "$[*].note");
        assertThat(notes).hasSize(20);
        assertThat(notes.get(0)).isEqualTo("n22");
        assertThat(notes.get(19)).isEqualTo("n3");
        assertThat(TenantApi.<Object>json(list, "$[0].createdBy")).isEqualTo(t.adminUserId().toString());
    }

    /**
     * Restaurar un respaldo antiguo devuelve site_home.draft_version/published_version atrás pero conserva el historial: las revisiones
     * nuevas tienen números de versión menores que las viejas. El historial sigue ordenado por fecha y la poda nunca borra lo recién publicado.
     */
    @Test
    void afterVersionsGoBackwardsTheHistoryStaysNewestFirstAndKeepsTheLatestPublish() {
        for (int i = 1; i <= 20; i++) {
            assertThat(save(draftVersion(), hero("Antes " + i))).hasStatusOk();
            assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"note\":\"antes" + i + "\"}")).hasStatusOk();
        }
        // como tras restaurar un respaldo de cuando la portada iba por la versión 1
        ownerJdbc().update("UPDATE site_home SET draft_version = 1, published_version = 1 WHERE tenant_id = ?", t.tenantId());
        for (int i = 1; i <= 3; i++) {
            assertThat(save(draftVersion(), hero("Después " + i))).hasStatusOk();
            assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"note\":\"despues" + i + "\"}")).hasStatusOk();
        }
        List<Object> notes = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[*].note");
        assertThat(notes).hasSize(20);
        assertThat(notes.subList(0, 4)).containsExactly("despues3", "despues2", "despues1", "antes20");
        assertThat(notes.get(19)).isEqualTo("antes4");
    }

    long publishAudits() {
        return settings.recentAudit(200).stream()
                .filter(a -> a.action().equals("site.home.publish") && a.detail().contains(t.tenantId().toString())).count();
    }

    int revisionCount() { return TenantApi.<List<Object>>json(api.get(admin, "/api/tenant/site/home/revisions"), "$[*].id").size(); }

    @Test
    void publishingAnUnchangedDraftIsANoOp() {
        assertThat(save(1, hero("Uno"))).hasStatusOk();
        var first = publish();
        assertThat(first).hasStatusOk();
        int published = TenantApi.json(first, "$.publishedVersion");
        String publishedAt = TenantApi.json(api.get(admin, "/api/tenant/site/home"), "$.publishedAt");   // tal como quedó en la base

        // segunda publicación seguida
        var again = publish();
        assertThat(again).hasStatusOk();
        assertThat(again).bodyJson().extractingPath("$.publishedVersion").isEqualTo(published);
        assertThat(again).bodyJson().extractingPath("$.publishedAt").isEqualTo(publishedAt);
        assertThat(again).bodyJson().extractingPath("$.dirty").isEqualTo(false);
        assertThat(revisionCount()).isEqualTo(1);
        assertThat(publishAudits()).isEqualTo(1);

        // tras descartar (el borrador vuelve a ser lo publicado, aunque su versión suba)
        assertThat(save(draftVersion(), hero("Cambio"))).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/site/home/discard", "")).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(revisionCount()).isEqualTo(1);
        assertThat(publishAudits()).isEqualTo(1);
    }

    @Test
    void publishingAfterRestoringAnOlderRevisionStillPublishes() {
        assertThat(save(1, hero("Uno"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(save(draftVersion(), hero("Dos"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        String oldest = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[1].id");
        assertThat(api.post(admin, "/api/tenant/site/home/revisions/" + oldest + "/restore", "")).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Uno");
        assertThat(revisionCount()).isEqualTo(3);
        assertThat(publishAudits()).isEqualTo(3);
        // una publicación con cambios pero inválidos sigue dando 422 (la portada pública no cambia)
        appJdbcUpdateDraft("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"x\",\"type\":\"nope\",\"props\":{}}]}");
        assertThat(publish()).hasStatus(422);
    }

    private void appJdbcUpdateDraft(String json) {
        ownerJdbc().update("UPDATE site_home SET draft = ?::jsonb, draft_version = draft_version + 1 WHERE tenant_id = ?", json, t.tenantId());
    }

    private JdbcTemplate ownerJdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
    }

    @Test
    void restoreGoesToTheDraftOnlyAndLeavesThePublishedUntouched() {
        assertThat(save(1, hero("Uno"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(save(2, hero("Dos"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        List<Object> ids = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[*].id");
        String first = ids.get(1).toString();                    // la más antigua (orden por fecha, la más reciente primero)

        assertThat(api.get(admin, "/api/tenant/site/home/revisions/" + first)).hasStatusOk()
                .bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Uno");
        int before = draftVersion();
        var r = api.post(admin, "/api/tenant/site/home/revisions/" + first + "/restore", "");
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.draftVersion").isEqualTo(before + 1);
        assertThat(r).bodyJson().extractingPath("$.dirty").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Uno");
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Dos");
        assertThat(api.get(admin, "/api/tenant/site/home/revisions/" + UUID.randomUUID())).hasStatus(404);
    }

    @Test
    void discardReturnsTheDraftToThePublishedOrEmpty() {
        assertThat(save(1, hero("Descartable"))).hasStatusOk();
        var empty = api.post(admin, "/api/tenant/site/home/discard", "");
        assertThat(empty).hasStatusOk().bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();
        assertThat(empty).bodyJson().extractingPath("$.dirty").isEqualTo(false);

        assertThat(save(draftVersion(), hero("Publicado"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(save(draftVersion(), hero("Otro"))).hasStatusOk();
        var back = api.post(admin, "/api/tenant/site/home/discard", "");
        assertThat(back).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Publicado");
        assertThat(back).bodyJson().extractingPath("$.dirty").isEqualTo(false);
    }

    @Test
    void everyAdminEndpointRequiresTheSiteManageCapability() {
        api.createUser(admin, "alumna");
        String student = api.login("alumna", "ClaveUser123");
        String rev = UUID.randomUUID().toString();
        assertThat(api.get(student, "/api/tenant/site/home")).hasStatus(403);
        assertThat(api.put(student, "/api/tenant/site/home/draft", "{\"expectedVersion\":1,\"content\":" + EMPTY + "}")).hasStatus(403);
        assertThat(api.post(student, "/api/tenant/site/home/publish", "{}")).hasStatus(403);
        assertThat(api.get(student, "/api/tenant/site/home/revisions")).hasStatus(403);
        assertThat(api.get(student, "/api/tenant/site/home/revisions/" + rev)).hasStatus(403);
        assertThat(api.post(student, "/api/tenant/site/home/revisions/" + rev + "/restore", "")).hasStatus(403);
        assertThat(api.put(student, "/api/tenant/site/home/settings", "{\"showToSignedIn\":true}")).hasStatus(403);
        assertThat(api.post(student, "/api/tenant/site/home/discard", "")).hasStatus(403);
    }

    @Test
    void hiddenAndDeletedFeaturedCoursesAreOmittedWithoutErrors() {
        String visible = course("VIS1");
        String hidden = course("HID1");
        String deleted = course("DEL1");
        assertThat(save(1, featured(visible, hidden, deleted))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.courses[*].id").asList().containsExactly(visible, hidden, deleted);

        assertThat(api.patch(admin, "/api/tenant/courses/" + hidden, "{\"visible\":false}")).hasStatusOk();
        assertThat(api.delete(admin, "/api/tenant/courses/" + deleted)).hasStatus(204);

        var pub = publicHome(t.host());
        assertThat(pub).hasStatusOk();
        assertThat(pub).bodyJson().extractingPath("$.courses[*].id").asList().containsExactly(visible);
        assertThat(pub).bodyJson().extractingPath("$.courses[0].fullName").isEqualTo("Curso VIS1");
        assertThat(pub).bodyJson().extractingPath("$.courses[0].summary").isEqualTo("Resumen VIS1");
        assertThat(pub).bodyJson().extractingPath("$.content.blocks[0].props.courseIds").asList().hasSize(3);   // el contenido no se toca
    }

    @Test
    void anotherInstitutionNeverSeesThisOnesHome() {
        String own = course("OWN1");
        assertThat(save(1, featured(own))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        TestFixtures.ProvisionedTenant other = fixtures.provision("home2");
        var pub = publicHome(other.host());
        assertThat(pub).hasStatusOk();
        assertThat(pub).bodyJson().extractingPath("$.content").isNull();
        assertThat(pub).bodyJson().extractingPath("$.courses").asList().isEmpty();

        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        var draft = otherApi.get(otherAdmin, "/api/tenant/site/home");
        assertThat(draft).bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();
        assertThat(otherApi.get(otherAdmin, "/api/tenant/site/home/revisions")).bodyJson().extractingPath("$").asList().isEmpty();
    }

    @Test
    void publishRestoreAreAudited() {
        assertThat(save(1, hero("A"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        String rev = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[0].id");
        assertThat(api.post(admin, "/api/tenant/site/home/revisions/" + rev + "/restore", "")).hasStatusOk();
        List<AuditEntry> audit = settings.recentAudit(100);
        assertThat(audit).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("site.home.publish");
            assertThat(a.actor()).isEqualTo(t.adminUserId());
            assertThat(a.detail()).contains(t.tenantId().toString());
        });
        assertThat(audit).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("site.home.restore");
            assertThat(a.actor()).isEqualTo(t.adminUserId());
        });
    }

    // ------------------------------------------------------------------ expectedVersion opcional en publicar, descartar y restaurar

    @Test
    void publishWithAStaleExpectedVersionConflictsAndPublishesNothing() {
        assertThat(save(1, hero("Uno"))).hasStatusOk();                       // draftVersion = 2
        var stale = api.post(admin, "/api/tenant/site/home/publish", "{\"expectedVersion\":1}");
        assertThat(stale).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VERSION_CONFLICT");
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.content").isNull();
        assertThat(revisionCount()).isZero();
        assertThat(publishAudits()).isZero();

        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"expectedVersion\":null,\"note\":\"a\"}")).hasStatusOk();   // null = ausente
        assertThat(save(draftVersion(), hero("Dos"))).hasStatusOk();
        int current = draftVersion();
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"expectedVersion\":" + current + ",\"note\":\"b\"}")).hasStatusOk();
        assertThat(publicHome(t.host())).bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Dos");
    }

    @Test
    void discardWithAStaleExpectedVersionConflictsAndKeepsTheDraft() {
        assertThat(save(1, hero("Mío"))).hasStatusOk();                       // draftVersion = 2
        var stale = api.post(admin, "/api/tenant/site/home/discard", "{\"expectedVersion\":1}");
        assertThat(stale).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VERSION_CONFLICT");
        assertThat(api.get(admin, "/api/tenant/site/home")).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Mío");

        var ok = api.post(admin, "/api/tenant/site/home/discard", "{\"expectedVersion\":2}");
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();
    }

    @Test
    void restoreWithAStaleExpectedVersionConflictsAndKeepsTheDraft() {
        assertThat(save(1, hero("Uno"))).hasStatusOk();
        assertThat(publish()).hasStatusOk();
        String rev = TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[0].id");
        assertThat(save(draftVersion(), hero("Otro"))).hasStatusOk();
        int current = draftVersion();

        var stale = api.post(admin, "/api/tenant/site/home/revisions/" + rev + "/restore", "{\"expectedVersion\":" + (current - 1) + "}");
        assertThat(stale).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VERSION_CONFLICT");
        assertThat(draftVersion()).isEqualTo(current);

        var ok = api.post(admin, "/api/tenant/site/home/revisions/" + rev + "/restore", "{\"expectedVersion\":" + current + "}");
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Uno");
    }

    @Test
    void concurrentPublishesOfTheSameDraftCreateOneRevisionAndOneAudit() throws Exception {
        assertThat(save(1, hero("Carrera"))).hasStatusOk();
        int expected = draftVersion();
        List<Integer> statuses = inParallel(2, i -> api.post(admin, "/api/tenant/site/home/publish",
                "{\"expectedVersion\":" + expected + ",\"note\":\"p" + i + "\"}").getResponse().getStatus());
        assertThat(statuses).containsExactly(200, 200);      // la segunda ve el borrador ya publicado: sin cambios
        assertThat(revisionCount()).isEqualTo(1);
        assertThat(publishAudits()).isEqualTo(1);
    }

    @Test
    void aSaveRacingAPublishWithTheOldExpectedVersionNeverPublishesTheWrongContent() throws Exception {
        assertThat(save(1, hero("Base"))).hasStatusOk();
        int expected = draftVersion();
        // hilo 0: guarda el borrador siguiente; hilo 1: publica esperando la versión anterior
        List<Integer> statuses = inParallel(2, i -> i == 0
                ? save(expected, hero("Nuevo")).getResponse().getStatus()
                : api.post(admin, "/api/tenant/site/home/publish", "{\"expectedVersion\":" + expected + "}").getResponse().getStatus());
        assertThat(statuses.get(0)).isEqualTo(200);
        var pub = publicHome(t.host());
        if (statuses.get(1) == 200) {
            // la publicación ganó la carrera: publicó exactamente lo que esperaba, no el guardado posterior
            assertThat(pub).bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Base");
            assertThat(publishAudits()).isEqualTo(1);
        } else {
            assertThat(statuses.get(1)).isEqualTo(409);
            assertThat(pub).bodyJson().extractingPath("$.content").isNull();
            assertThat(publishAudits()).isZero();
        }
    }

    /** Lanza {@code n} tareas a la vez tras una barrera y devuelve sus resultados en orden de índice. */
    private static List<Integer> inParallel(int n, java.util.function.IntFunction<Integer> task) throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        try {
            java.util.concurrent.CyclicBarrier gate = new java.util.concurrent.CyclicBarrier(n);
            List<java.util.concurrent.Future<Integer>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                int idx = i;
                fs.add(pool.submit(() -> { gate.await(10, java.util.concurrent.TimeUnit.SECONDS); return task.apply(idx); }));
            }
            List<Integer> out = new java.util.ArrayList<>();
            for (var f : fs) out.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ lectura sin bloqueo de escritura

    @Test
    void readingTheAdminHomeDoesNotTakeTheWriteLock() throws Exception {
        assertThat(save(1, hero("Existe"))).hasStatusOk();       // la fila ya existe: la lectura no debe necesitar bloquearla
        try (java.sql.Connection holder = ownerJdbc().getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (var st = holder.createStatement()) {
                st.execute("SELECT 1 FROM site_home WHERE tenant_id = '" + t.tenantId() + "' FOR UPDATE");
                var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
                try {
                    var future = pool.submit(() -> api.get(admin, "/api/tenant/site/home").getResponse().getStatus());
                    assertThat(future.get(8, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
                } finally {
                    holder.rollback();
                    pool.shutdownNow();
                }
            }
        }
    }
}
