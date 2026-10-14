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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class AiCatalogTest extends AbstractIntegrationTest {

    @Autowired AiCatalog catalog;
    @Autowired AiRouter router;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void reset() {
        catalog.afterQueryHook = null;
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL, fallback_model_id = NULL, temperature = 0.30, max_tokens = NULL");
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
        catalog.assign(AiSlot.TEACHER, p, f, 0.0, 512);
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
        assertThatThrownBy(() -> catalog.assign(AiSlot.EMBEDDING, chat, null, 0.3, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, emb, null, 0.3, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, off, null, 0.3, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> catalog.assign(AiSlot.STUDENT, chat, chat, 0.3, null)).isInstanceOf(DomainException.class);
        catalog.assign(AiSlot.EMBEDDING, emb, null, 0.0, null);
        assertThat(router.resolve(AiSlot.EMBEDDING).hasFallback()).isFalse();
    }

    @Test
    void embeddingSlotHasNoFallback() {
        UUID emb = catalog.create(input("test/e1", AiModelSpec.Kind.EMBEDDING, true));
        UUID other = catalog.create(input("test/e2", AiModelSpec.Kind.EMBEDDING, true));
        assertThatThrownBy(() -> catalog.assign(AiSlot.EMBEDDING, emb, other, 0.0, null)).isInstanceOf(DomainException.class)
                .extracting("code").isEqualTo(ErrorCode.VALIDATION);
        // defensa: aunque la fila traiga un respaldo (SQL directo), el plan de Embeddings no lo expone
        catalog.assign(AiSlot.EMBEDDING, emb, null, 0.0, null);
        jdbc.update("UPDATE ai_assignment SET fallback_model_id = ? WHERE slot = 'EMBEDDING'", other);
        catalog.invalidate();
        assertThat(router.resolve(AiSlot.EMBEDDING).hasFallback()).isFalse();
    }

    @Test
    void inactivePrimaryIsNotConfiguredAndInactiveFallbackIsIgnored() {
        UUID p = catalog.create(input("test/p2", AiModelSpec.Kind.CHAT, true));
        UUID f = catalog.create(input("test/f2", AiModelSpec.Kind.CHAT, true));
        catalog.assign(AiSlot.STUDENT, p, f, 0.3, null);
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
