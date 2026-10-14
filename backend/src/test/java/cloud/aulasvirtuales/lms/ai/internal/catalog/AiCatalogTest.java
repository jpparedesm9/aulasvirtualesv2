package cloud.aulasvirtuales.lms.ai.internal.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.ModelInput;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import javax.sql.DataSource;

class AiCatalogTest extends AbstractIntegrationTest {

    @Autowired AiCatalog catalog;
    @Autowired AiRouter router;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;

    @AfterEach
    void reset() {
        catalog.afterQueryHook = null;
        jdbc.update("DELETE FROM ai_assignment_model");
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL, temperature = 0.30, max_tokens = NULL");
        jdbc.update("DELETE FROM ai_model WHERE model_id LIKE 'test/%'");
        jdbc.update("UPDATE ai_model SET active = false");
        catalog.invalidate();
    }

    static ModelInput input(String modelId, AiModelSpec.Kind kind, boolean active) {
        return new ModelInput(AiProvider.DEEPINFRA, kind, modelId, "Test " + modelId, new BigDecimal("0.10"), new BigDecimal("0.20"), null,
                7, true, kind == AiModelSpec.Kind.EMBEDDING ? 1024 : null, Map.of("reasoning_effort", "low"), active, 5, "nota");
    }

    @Test
    void anthropicEmbeddingIsRejectedOnCreateAndUpdate() {
        ModelInput emb = new ModelInput(AiProvider.ANTHROPIC, AiModelSpec.Kind.EMBEDDING, "test/ae", "Test", new BigDecimal("0.10"), new BigDecimal("0.20"), null,
                7, false, 1024, Map.of(), false, 5, null);
        assertThatThrownBy(() -> catalog.create(emb)).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.args()).containsExactly("provider: Anthropic no ofrece embeddings"));
        UUID id = catalog.create(input("test/ok", AiModelSpec.Kind.CHAT, false));
        assertThatThrownBy(() -> catalog.update(id, emb)).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.args()).containsExactly("provider: Anthropic no ofrece embeddings"));
    }

    private UUID chat(String id) { return catalog.create(input("test/" + id, AiModelSpec.Kind.CHAT, true)); }

    @Test
    void assignChainPersistsOrder() {
        UUID a = chat("ca"), b = chat("cb"), c = chat("cc"), d = chat("cd");
        catalog.assign(AiSlot.TEACHER, a, List.of(b, c, d), 0.3, null);
        assertThat(catalog.assignments().get(AiSlot.TEACHER).fallbackIds()).containsExactly(b, c, d);
        catalog.assign(AiSlot.TEACHER, a, List.of(d, b), 0.3, null);   // reemplaza, no acumula
        catalog.invalidate();
        assertThat(catalog.assignments().get(AiSlot.TEACHER).fallbackIds()).containsExactly(d, b);
        assertThat(jdbc.queryForList("SELECT model_id FROM ai_assignment_model WHERE slot = 'TEACHER' ORDER BY position", UUID.class)).containsExactly(d, b);
    }

    @Test
    void assignRejectsDuplicatesPrimaryInChainOverFiveAndInactiveOrWrongKind() {
        UUID a = chat("ra"), b = chat("rb"), c = chat("rc"), d = chat("rd"), e = chat("re"), f = chat("rf");
        UUID off = catalog.create(input("test/roff", AiModelSpec.Kind.CHAT, false));
        UUID emb = catalog.create(input("test/remb", AiModelSpec.Kind.EMBEDDING, true));
        for (List<UUID> bad : List.of(List.of(b, b), List.of(a), List.of(b, c, d, e, f), List.of(off), List.of(emb))) {
            assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, a, bad, 0.3, null)).isInstanceOfSatisfying(DomainException.class, ex -> {
                assertThat(ex.code()).isEqualTo(ErrorCode.VALIDATION);
                assertThat(ex.args()[0].toString()).startsWith("fallbackModelIds:");
            });
        }
        assertThat(catalog.assignments().get(AiSlot.STUDENT).fallbackIds()).isEmpty();
        catalog.assign(AiSlot.STUDENT, a, List.of(b, c, d, e), 0.3, null);   // exactamente MAX_CHAIN = 5 es válido
        assertThat(AiCatalog.MAX_CHAIN).isEqualTo(5);
    }

    @Test
    void embeddingRejectsAnyFallback() {
        UUID e1 = catalog.create(input("test/em1", AiModelSpec.Kind.EMBEDDING, true));
        UUID e2 = catalog.create(input("test/em2", AiModelSpec.Kind.EMBEDDING, true));
        assertThatThrownBy(() -> catalog.assign(AiSlot.EMBEDDING, e1, List.of(e2), 0.0, null)).isInstanceOfSatisfying(DomainException.class,
                ex -> assertThat(ex.args()[0].toString()).startsWith("fallbackModelIds:"));
    }

    @Test
    void isAssignedSeesModelsInTheChain() {
        UUID a = chat("ia"), b = chat("ib"), c = chat("ic"), out = chat("io");
        catalog.assign(AiSlot.TEACHER, a, List.of(b, c), 0.3, null);
        assertThat(catalog.isAssigned(a)).isTrue();
        assertThat(catalog.isAssigned(b)).isTrue();
        assertThat(catalog.isAssigned(c)).isTrue();
        assertThat(catalog.isAssigned(out)).isFalse();
    }

    @Test
    void claudeModelsAreSeededInactiveWithoutPricesAndAnthropicEmbeddingViolatesCheck() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT active, price_in, price_out, price_cached FROM ai_model WHERE provider = 'ANTHROPIC'");
        assertThat(rows).hasSizeGreaterThanOrEqualTo(3).allSatisfy(r -> {
            assertThat(r.get("active")).isEqualTo(false);
            assertThat(r.get("price_in")).isNull();
            assertThat(r.get("price_out")).isNull();
            assertThat(r.get("price_cached")).isNull();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_model WHERE provider = 'ANTHROPIC' AND model_id IN ('claude-sonnet-5-5','claude-haiku-5-5','claude-opus-5-5')", Integer.class)).isEqualTo(3);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO ai_model (id, provider, kind, model_id, label, max_concurrency, supports_json, dimensions, active, sort_order) "
                + "VALUES (gen_random_uuid(), 'ANTHROPIC', 'EMBEDDING', 'test/db-ae', 'x', 1, false, 8, false, 1)")).isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * Ejecuta el fichero V29 real sobre tablas TEMPORALES que imitan el esquema de V16 (la BD de pruebas ya está migrada y el rol
     * de la app no puede crear esquemas). Única adaptación: CREATE TABLE → CREATE TEMP TABLE, para que ai_assignment_model
     * no choque con la tabla real; las tablas temporales tienen prioridad en la búsqueda de nombres, así que el resto del SQL
     * (INSERT ... SELECT, DROP COLUMN) corre tal cual contra las temporales.
     */
    @Test
    void migrationKeepsExistingFallback() throws Exception {
        String v29 = new String(new ClassPathResource("db/migration/V29__ai_assignment_chain.sql").getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                .replace("CREATE TABLE ai_assignment_model", "CREATE TEMP TABLE ai_assignment_model");
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            try {
                st.execute("CREATE TEMP TABLE ai_model (id uuid PRIMARY KEY)");
                st.execute("""
                        CREATE TEMP TABLE ai_assignment (slot text PRIMARY KEY, primary_model_id uuid REFERENCES ai_model(id),
                          fallback_model_id uuid REFERENCES ai_model(id),
                          CHECK (primary_model_id IS NULL OR fallback_model_id IS NULL OR primary_model_id <> fallback_model_id))""");
                st.execute("INSERT INTO ai_model VALUES ('00000000-0000-0000-0000-00000000000a'), ('00000000-0000-0000-0000-00000000000f')");
                st.execute("""
                        INSERT INTO ai_assignment VALUES ('TEACHER', '00000000-0000-0000-0000-00000000000a', '00000000-0000-0000-0000-00000000000f'),
                          ('STUDENT', '00000000-0000-0000-0000-00000000000a', NULL), ('EMBEDDING', NULL, NULL)""");
                st.execute(v29);
                try (var rs = st.executeQuery("SELECT slot, position, model_id FROM ai_assignment_model ORDER BY slot")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("TEACHER");
                    assertThat(rs.getInt(2)).isEqualTo(1);
                    assertThat(rs.getString(3)).isEqualTo("00000000-0000-0000-0000-00000000000f");
                    assertThat(rs.next()).isFalse();   // solo el respaldo no nulo se copia
                }
                try (var rs = st.executeQuery("SELECT count(*) FROM pg_attribute WHERE attrelid = 'ai_assignment'::regclass AND attname = 'fallback_model_id' AND NOT attisdropped")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isZero();
                }
                try (var rs = st.executeQuery("SELECT count(*) FROM pg_constraint WHERE conrelid = 'ai_assignment'::regclass AND contype = 'c'")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isZero();   // el CHECK primary <> fallback cayó con la columna
                }
            } finally {
                st.execute("DROP TABLE IF EXISTS pg_temp.ai_assignment_model");
                st.execute("DROP TABLE IF EXISTS pg_temp.ai_assignment");
                st.execute("DROP TABLE IF EXISTS pg_temp.ai_model");
            }
        }
    }

    @Test
    void seedIsVisibleAndInactive() {
        assertThat(catalog.models()).hasSizeGreaterThanOrEqualTo(8).noneMatch(AiModelSpec::active);
        assertThat(catalog.assignments()).containsKeys(AiSlot.TEACHER, AiSlot.STUDENT, AiSlot.EMBEDDING);
    }

    @Test
    void crudRoundTripKeepsExtraParams() {
        UUID id = catalog.create(input("test/a", AiModelSpec.Kind.CHAT, true));
        AiModelSpec s = catalog.byId(id).orElseThrow();
        assertThat(s.extraParams()).containsEntry("reasoning_effort", "low");
        assertThat(s.maxConcurrency()).isEqualTo(7);
        assertThat(s.key()).isEqualTo("DEEPINFRA:test/a");
        catalog.update(id, input("test/a", AiModelSpec.Kind.CHAT, false));
        catalog.recordTest(id, true, 123);
        s = catalog.byId(id).orElseThrow();
        assertThat(s.active()).isFalse();
        assertThat(s.lastTestOk()).isTrue();
        assertThat(s.lastTestMs()).isEqualTo(123);
        catalog.delete(id);
        assertThat(catalog.byId(id)).isEmpty();
    }

    @Test
    void duplicateModelIdIsConflict() {
        catalog.create(input("test/dup", AiModelSpec.Kind.CHAT, true));
        assertThatThrownBy(() -> catalog.create(input("test/dup", AiModelSpec.Kind.CHAT, true)))
                .isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void routerResolvesPrimaryAndFallbackAndFailsWhenMissing() {
        assertThatThrownBy(() -> router.resolve(AiSlot.TEACHER)).isInstanceOf(DomainException.class)
                .extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
        UUID p = catalog.create(input("test/p", AiModelSpec.Kind.CHAT, true));
        UUID f = catalog.create(input("test/f", AiModelSpec.Kind.CHAT, true));
        catalog.assign(AiSlot.TEACHER, p, List.of(f), 0.0, 512);
        AiPlan plan = router.resolve(AiSlot.TEACHER);
        assertThat(plan.primary().id()).isEqualTo(p);
        assertThat(plan.fallback().id()).isEqualTo(f);
        assertThat(plan.temperature()).isEqualTo(0.0);
        assertThat(plan.maxTokens()).isEqualTo(512);
        assertThat(catalog.isAssigned(p)).isTrue();
        assertThat(catalog.isAssigned(f)).isTrue();
    }

    @Test
    void assignValidatesKindActiveAndDistinct() {
        UUID chat = catalog.create(input("test/c", AiModelSpec.Kind.CHAT, true));
        UUID emb = catalog.create(input("test/e", AiModelSpec.Kind.EMBEDDING, true));
        UUID off = catalog.create(input("test/off", AiModelSpec.Kind.CHAT, false));
        assertThatThrownBy(() -> catalog.assign(AiSlot.EMBEDDING, chat, List.of(), 0.3, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, emb, List.of(), 0.3, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, off, List.of(), 0.3, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, chat, List.of(chat), 0.3, null)).isInstanceOf(DomainException.class);
        catalog.assign(AiSlot.EMBEDDING, emb, List.of(), 0.0, null);
        assertThat(router.resolve(AiSlot.EMBEDDING).hasFallback()).isFalse();
    }

    @Test
    void embeddingSlotHasNoFallback() {
        UUID emb = catalog.create(input("test/e1", AiModelSpec.Kind.EMBEDDING, true));
        UUID other = catalog.create(input("test/e2", AiModelSpec.Kind.EMBEDDING, true));
        assertThatThrownBy(() -> catalog.assign(AiSlot.EMBEDDING, emb, List.of(other), 0.0, null)).isInstanceOf(DomainException.class)
                .extracting("code").isEqualTo(ErrorCode.VALIDATION);
        // defensa: aunque la fila traiga un respaldo (SQL directo), el plan de Embeddings no lo expone
        catalog.assign(AiSlot.EMBEDDING, emb, List.of(), 0.0, null);
        jdbc.update("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES ('EMBEDDING', 1, ?)", other);
        catalog.invalidate();
        assertThat(router.resolve(AiSlot.EMBEDDING).hasFallback()).isFalse();
    }

    @Test
    void inactivePrimaryIsNotConfiguredAndInactiveFallbackIsIgnored() {
        UUID p = catalog.create(input("test/p2", AiModelSpec.Kind.CHAT, true));
        UUID f = catalog.create(input("test/f2", AiModelSpec.Kind.CHAT, true));
        catalog.assign(AiSlot.STUDENT, p, List.of(f), 0.3, null);
        jdbc.update("UPDATE ai_model SET active = false WHERE id = ?", f);
        catalog.invalidate();
        assertThat(router.resolve(AiSlot.STUDENT).hasFallback()).isFalse();
        jdbc.update("UPDATE ai_model SET active = false WHERE id = ?", p);
        catalog.invalidate();
        assertThatThrownBy(() -> router.resolve(AiSlot.STUDENT)).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
    }

    @Test
    void invalidateDuringLoadIsNotOverwrittenByStaleSnapshot() {
        UUID id = catalog.create(input("test/gen", AiModelSpec.Kind.CHAT, true));
        catalog.afterQueryHook = () -> {
            catalog.afterQueryHook = null;
            // otra "réplica/hilo" confirma una mutación y invalida justo después de que la carga leyó las filas
            jdbc.update("UPDATE ai_model SET label = 'cambiado' WHERE id = ?", id);
            catalog.invalidate();
        };
        assertThat(catalog.models()).anyMatch(m -> m.id().equals(id) && m.label().equals("Test test/gen"));   // la carga en curso devuelve lo leído
        assertThat(catalog.byId(id).orElseThrow().label()).isEqualTo("cambiado");                           // pero no lo cacheó
    }

    @Test
    void concurrentReadersAfterExpiryReloadOnlyOnce() throws Exception {
        catalog.invalidate();
        AtomicInteger loads = new AtomicInteger();
        catalog.afterQueryHook = () -> {
            loads.incrementAndGet();
            try { Thread.sleep(150); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        int n = 8;
        CountDownLatch go = new CountDownLatch(1);
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) {
            ts[i] = new Thread(() -> {
                try { go.await(); } catch (InterruptedException e) { return; }
                catalog.models();
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) t.join();
        assertThat(loads.get()).isEqualTo(1);
    }
}
