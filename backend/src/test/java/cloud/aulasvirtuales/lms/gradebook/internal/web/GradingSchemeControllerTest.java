package cloud.aulasvirtuales.lms.gradebook.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

class GradingSchemeControllerTest extends AbstractIntegrationTest {

    static final String SCHEME = "/api/tenant/grading/scheme";
    static final String TEMPLATE = "/api/tenant/grading/template";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant tenant;
    TenantApi api;
    String admin;
    String student;

    @BeforeEach
    void setUp() {
        tenant = fixtures.provision("grading-cfg");
        api = new TenantApi(mvc, tenant.host());
        admin = api.login(tenant.adminEmail(), tenant.adminPassword());
        api.createUser(admin, "alumnonotas");
        student = api.login("alumnonotas", "ClaveUser123");
    }

    static String node(String id, String kind, String name, String method, String weight, String children) {
        return "{" + (id == null ? "" : "\"id\":\"" + id + "\",") + "\"kind\":\"" + kind + "\",\"name\":\"" + name + "\",\"method\":\"" + method
                + "\",\"weight\":" + weight + ",\"children\":[" + children + "]}";
    }

    static String template(String... nodes) {
        return "{\"editable\":true,\"nodes\":[" + String.join(",", nodes) + "]}";
    }

    void assertInvalid(MvcTestResult r, String field) {
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(r).bodyJson().extractingPath("$.errors[0].field").isEqualTo(field);
    }

    @Test
    void defaultsToScale10PassingSevenWithoutBands() {
        var r = api.get(admin, SCHEME);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.scale").isEqualTo(10);
        assertThat(r).bodyJson().extractingPath("$.passing").isEqualTo(7.0);
        assertThat(r).bodyJson().extractingPath("$.courseMayOverride").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.bands").asList().isEmpty();
    }

    @Test
    void savesScale100WithPassingSeventyAndBands() {
        var put = api.put(admin, SCHEME, "{\"scale\":100,\"passing\":70,\"courseMayOverride\":false,\"bands\":["
                + "{\"from\":0,\"to\":69.99,\"label\":\"No alcanza\"},{\"from\":70,\"to\":100,\"label\":\"Alcanza\"}]}");
        assertThat(put).hasStatusOk();
        var r = api.get(admin, SCHEME);
        assertThat(r).bodyJson().extractingPath("$.scale").isEqualTo(100);
        assertThat(r).bodyJson().extractingPath("$.passing").isEqualTo(70.0);
        assertThat(r).bodyJson().extractingPath("$.courseMayOverride").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.bands[1].label").isEqualTo("Alcanza");
    }

    @Test
    void passingDefaultsToTheScaleWhenOmitted() {
        assertThat(api.put(admin, SCHEME, "{\"scale\":100}")).hasStatusOk();
        assertThat(api.get(admin, SCHEME)).bodyJson().extractingPath("$.passing").isEqualTo(70.0);
    }

    @Test
    void rejectsAScaleOtherThan10Or100AndPassingOutsideTheScale() {
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":20,\"passing\":7}"), "scale");
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":10,\"passing\":11}"), "passing");
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":10,\"passing\":0}"), "passing");
    }

    @Test
    void overlappingBandsAreRejectedAndNothingIsSaved() {
        var r = api.put(admin, SCHEME, "{\"scale\":10,\"passing\":7,\"bands\":["
                + "{\"from\":0,\"to\":6.99,\"label\":\"Bajo\"},{\"from\":6,\"to\":10,\"label\":\"Alto\"}]}");
        assertInvalid(r, "bands[1].from");
        assertThat(api.get(admin, SCHEME)).bodyJson().extractingPath("$.bands").asList().isEmpty();
    }

    @Test
    void bandsWithGapsOrNotCoveringTheScaleAreRejected() {
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":10,\"bands\":["
                + "{\"from\":0,\"to\":5,\"label\":\"Bajo\"},{\"from\":7,\"to\":10,\"label\":\"Alto\"}]}"), "bands[1].from");
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":10,\"bands\":[{\"from\":1,\"to\":10,\"label\":\"Todo\"}]}"), "bands[0].from");
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":10,\"bands\":[{\"from\":0,\"to\":9,\"label\":\"Casi\"}]}"), "bands[0].to");
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":10,\"bands\":[{\"from\":0,\"to\":10,\"label\":\"\"}]}"), "bands[0].label");
    }

    @Test
    void savingTheSchemeKeepsTheOtherSettingsSections() {
        assertThat(api.put(admin, "/api/tenant/settings", "{\"settings\":{\"password\":{\"minLength\":11}}}")).hasStatusOk();
        assertThat(api.put(admin, SCHEME, "{\"scale\":100,\"passing\":60}")).hasStatusOk();
        var s = api.get(admin, "/api/tenant/settings");
        assertThat(s).bodyJson().extractingPath("$.settings.password.minLength").isEqualTo(11);
        assertThat(s).bodyJson().extractingPath("$.settings.grading.scale").isEqualTo(100);
    }

    @Test
    void emptyTemplateByDefault() {
        var r = api.get(admin, TEMPLATE);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.editable").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.nodes").asList().isEmpty();
    }

    @Test
    void savesATemplateAndAssignsStableIds() {
        String body = template(
                node(null, "BLOCK", "Trimestre 1", "PERCENT", "50.00",
                        node(null, "CATEGORY", "Formativa", "SUM", "70", "") + "," + node(null, "CATEGORY", "Sumativa", "SUM", "30", "")),
                node(null, "BLOCK", "Trimestre 2", "SUM", "50", ""));
        var put = api.put(admin, TEMPLATE, body);
        assertThat(put).hasStatusOk();
        var r = api.get(admin, TEMPLATE);
        assertThat(r).bodyJson().extractingPath("$.nodes").asList().hasSize(2);
        assertThat(r).bodyJson().extractingPath("$.nodes[0].children").asList().hasSize(2);
        String id0 = TenantApi.json(r, "$.nodes[0].id");
        assertThat(java.util.UUID.fromString(id0)).isNotNull();
        assertThat(id0).isNotEqualTo(TenantApi.<String>json(r, "$.nodes[1].id"));
    }

    @Test
    void idsSurviveRenamingAndReordering() {
        api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "SUM", "50", ""), node(null, "BLOCK", "T2", "SUM", "50", "")));
        var first = api.get(admin, TEMPLATE);
        String a = TenantApi.json(first, "$.nodes[0].id");
        String b = TenantApi.json(first, "$.nodes[1].id");

        api.put(admin, TEMPLATE, template(node(b, "BLOCK", "Segundo trimestre", "SUM", "60", ""), node(a, "BLOCK", "Primer trimestre", "SUM", "40", "")));
        var r = api.get(admin, TEMPLATE);
        assertThat(r).bodyJson().extractingPath("$.nodes[0].id").isEqualTo(b);
        assertThat(r).bodyJson().extractingPath("$.nodes[0].name").isEqualTo("Segundo trimestre");
        assertThat(r).bodyJson().extractingPath("$.nodes[1].id").isEqualTo(a);
    }

    @Test
    void percentChildrenMustSumExactly100() {
        var r = api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "PERCENT", "100",
                node(null, "CATEGORY", "A", "SUM", "60", "") + "," + node(null, "CATEGORY", "B", "SUM", "30", ""))));
        assertInvalid(r, "nodes[0].children");
        assertThat(api.get(admin, TEMPLATE)).bodyJson().extractingPath("$.nodes").asList().isEmpty();
    }

    @Test
    void firstLevelWeightsMustSum100() {
        assertInvalid(api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "SUM", "50", ""), node(null, "BLOCK", "T2", "SUM", "40", ""))), "nodes");
    }

    @Test
    void depthThreeIsRejected() {
        var r = api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "PERCENT", "100",
                node(null, "CATEGORY", "A", "PERCENT", "100", node(null, "CATEGORY", "Demasiado", "SUM", "100", "")))));
        assertInvalid(r, "nodes[0].children[0].children");
    }

    /** Un nodo «Porcentajes» sin hijos dejaría cada tarea que cae en él al 0 % sin aviso: todo el bloque quedaría «sin nota». */
    @Test
    void aPercentNodeWithoutChildrenIsRejected() {
        var top = api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "PERCENT", "100", "")));
        assertInvalid(top, "nodes[0].children");
        assertThat(top).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("percent_without_children");
        var inner = api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "PERCENT", "100", node(null, "CATEGORY", "A", "PERCENT", "100", ""))));
        assertInvalid(inner, "nodes[0].children[0].children");
        assertThat(inner).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("percent_without_children");
        assertThat(api.get(admin, TEMPLATE)).bodyJson().extractingPath("$.nodes").asList().isEmpty();
    }

    @Test
    void aCategoryInsideASumNodeIsRejected() {
        var r = api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "SUM", "100",
                node(null, "CATEGORY", "A", "SUM", "100", ""))));
        assertInvalid(r, "nodes[0].children");
    }

    @Test
    void invalidMethodKindNameAndDatesAreRejected() {
        assertInvalid(api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "AVERAGE", "100", ""))), "nodes[0].method");
        assertInvalid(api.put(admin, TEMPLATE, template(node(null, "FOLDER", "T1", "SUM", "100", ""))), "nodes[0].kind");
        assertInvalid(api.put(admin, TEMPLATE, template(node(null, "BLOCK", " ", "SUM", "100", ""))), "nodes[0].name");
        assertInvalid(api.put(admin, TEMPLATE, "{\"editable\":true,\"nodes\":[{\"kind\":\"BLOCK\",\"name\":\"T1\",\"method\":\"SUM\",\"weight\":100,"
                + "\"startsOn\":\"2026-09-30\",\"endsOn\":\"2026-09-01\",\"children\":[]}]}"), "nodes[0].endsOn");
    }

    @Test
    void editableFlagIsKeptAndAnEmptyTemplateClearsIt() {
        assertThat(api.put(admin, TEMPLATE, "{\"editable\":false,\"nodes\":[" + node(null, "CATEGORY", "Tareas", "SUM", "100", "") + "]}")).hasStatusOk();
        assertThat(api.get(admin, TEMPLATE)).bodyJson().extractingPath("$.editable").isEqualTo(false);
        assertThat(api.put(admin, TEMPLATE, "{\"editable\":true,\"nodes\":[]}")).hasStatusOk();
        var r = api.get(admin, TEMPLATE);
        assertThat(r).bodyJson().extractingPath("$.nodes").asList().isEmpty();
        assertThat(r).bodyJson().extractingPath("$.editable").isEqualTo(true);
    }

    @Test
    void requiresTheSettingsCapability() {
        assertThat(api.get(student, SCHEME)).hasStatus(403);
        assertThat(api.put(student, SCHEME, "{\"scale\":10}")).hasStatus(403);
        assertThat(api.get(student, TEMPLATE)).hasStatus(403);
        assertThat(api.put(student, TEMPLATE, template())).hasStatus(403);
    }

    /**
     * Quien cierra un bloque en todos los cursos de un periodo ({@code period:manage}) elige el bloque de la plantilla: puede leerla
     * aunque no administre los ajustes de la institución; cambiarla y el esquema siguen pidiendo {@code tenant:settings:manage}.
     */
    @Test
    void aPeriodManagerReadsTheTemplateButCannotChangeIt() {
        assertThat(api.put(admin, TEMPLATE, template(node(null, "BLOCK", "T1", "SUM", "100", "")))).hasStatusOk();
        UUID managerId = UUID.fromString(api.createUser(admin, "periodos"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.tenantId().toString());
            UUID role = UUID.randomUUID();
            jdbc.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'periodos', 'Periodos')", role, tenant.tenantId());
            jdbc.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, 'period:manage', id, 1 FROM scope_node WHERE level = 10", tenant.tenantId(), role);
            jdbc.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, id FROM scope_node WHERE level = 10", tenant.tenantId(), managerId, role);
        });
        String manager = api.login("periodos", "ClaveUser123");

        assertThat(api.get(manager, TEMPLATE)).hasStatusOk().bodyJson().extractingPath("$.nodes[0].name").isEqualTo("T1");
        assertThat(api.put(manager, TEMPLATE, template())).hasStatus(403);
        assertThat(api.get(manager, SCHEME)).hasStatus(403);
        assertThat(api.put(manager, SCHEME, "{\"scale\":10}")).hasStatus(403);
    }

    @Test
    void genericSettingsUpdateNeverTouchesTheStoredScheme() {
        assertThat(api.put(admin, SCHEME, "{\"scale\":100,\"passing\":60}")).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/settings", "{\"settings\":{\"password\":{\"minLength\":9}}}")).hasStatusOk();
        assertThat(api.get(admin, SCHEME)).bodyJson().extractingPath("$.scale").isEqualTo(100);
        assertThat(api.put(admin, "/api/tenant/settings",
                "{\"settings\":{\"password\":{\"minLength\":9},\"grading\":{\"scale\":10,\"passing\":1}}}")).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/settings", "{\"settings\":{\"grading\":\"basura\"}}")).hasStatusOk();
        var r = api.get(admin, SCHEME);
        assertThat(r).bodyJson().extractingPath("$.scale").isEqualTo(100);
        assertThat(r).bodyJson().extractingPath("$.passing").isEqualTo(60.0);
    }

    @Test
    void schemePutIsAFullReplaceSoOldBandsOutOfTheNewScaleAreRejected() {
        assertThat(api.put(admin, SCHEME, "{\"scale\":10,\"bands\":[{\"from\":0,\"to\":10,\"label\":\"Todo\"}]}")).hasStatusOk();
        assertInvalid(api.put(admin, SCHEME, "{\"scale\":100,\"bands\":[{\"from\":0,\"to\":10,\"label\":\"Todo\"}]}"), "bands[0].to");
        assertThat(api.get(admin, SCHEME)).bodyJson().extractingPath("$.scale").isEqualTo(10);
    }

    @Test
    void concurrentWritesToDifferentSettingsSectionsBothSurvive() throws Exception {
        for (int round = 0; round < 5; round++) {
            int minLength = 8 + round;
            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            var go = new java.util.concurrent.CountDownLatch(1);
            var a = pool.submit(() -> { go.await(); return api.put(admin, SCHEME, "{\"scale\":100,\"passing\":65}"); });
            var b = pool.submit(() -> { go.await();
                return api.put(admin, "/api/tenant/settings", "{\"settings\":{\"password\":{\"minLength\":" + minLength + "}}}"); });
            go.countDown();
            assertThat(a.get()).hasStatusOk();
            assertThat(b.get()).hasStatusOk();
            pool.shutdown();
            var s = api.get(admin, "/api/tenant/settings");
            assertThat(s).bodyJson().extractingPath("$.settings.password.minLength").isEqualTo(minLength);
            assertThat(s).bodyJson().extractingPath("$.settings.grading.scale").isEqualTo(100);
            api.put(admin, SCHEME, "{\"scale\":10}");
        }
    }

    /**
     * Determinista: otra transacción tiene la fila de la institución bloqueada; el PUT del esquema espera justo a ella (se comprueba en
     * {@code pg_blocking_pids}, sin dormir a ciegas) y, cuando la otra confirma su sección, lee la fila nueva: no pisa lo que la otra
     * escribió.
     */
    @Test
    void theSchemeWriteWaitsForTheTenantRowAndKeepsTheOtherSection() throws Exception {
        try (java.sql.Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            int otherPid;
            try (java.sql.Statement st = other.createStatement()) {
                try (var rs = st.executeQuery("SELECT pg_backend_pid()")) { rs.next(); otherPid = rs.getInt(1); }
                st.execute("SELECT set_config('app.tenant_id', '" + tenant.tenantId() + "', true)");
                st.execute("SELECT id FROM tenant WHERE id = '" + tenant.tenantId() + "' FOR UPDATE");
            }
            var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                var put = pool.submit(() -> api.put(admin, SCHEME, "{\"scale\":100,\"passing\":65}"));
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
                while (!blockedBy(otherPid)) {
                    assertThat(put.isDone()).as("the scheme write should wait for the tenant row").isFalse();
                    assertThat(System.nanoTime()).as("the scheme write never waited for the tenant row").isLessThan(deadline);
                    Thread.sleep(20);
                }
                try (java.sql.Statement st = other.createStatement()) {
                    st.execute("UPDATE tenant SET settings = settings || '{\"password\":{\"minLength\":11}}'::jsonb WHERE id = '" + tenant.tenantId() + "'");
                }
                other.commit();
                assertThat(put.get(20, java.util.concurrent.TimeUnit.SECONDS)).hasStatusOk();
            } finally {
                pool.shutdownNow();
            }
        }
        var s = api.get(admin, "/api/tenant/settings");
        assertThat(s).bodyJson().extractingPath("$.settings.password.minLength").isEqualTo(11);
        assertThat(s).bodyJson().extractingPath("$.settings.grading.scale").isEqualTo(100);
    }

    /** Alguna sesión de esta base espera a la transacción {@code pid}. */
    boolean blockedBy(int pid) {
        Integer n = new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND ? = ANY(pg_blocking_pids(pid))", Integer.class, pid);
        return n != null && n > 0;
    }
}
