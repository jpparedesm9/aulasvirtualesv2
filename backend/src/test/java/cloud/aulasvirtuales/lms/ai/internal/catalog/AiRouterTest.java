package cloud.aulasvirtuales.lms.ai.internal.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class AiRouterTest extends AbstractIntegrationTest {

    @Autowired AiCatalog catalog;
    @Autowired AiRouter router;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void reset() {
        jdbc.update("DELETE FROM ai_assignment_model");
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL, temperature = 0.30, max_tokens = NULL");
        jdbc.update("DELETE FROM ai_model WHERE model_id LIKE 'test/%'");
        jdbc.update("UPDATE ai_model SET active = false");
        catalog.invalidate();
    }

    private UUID chat(String id) { return catalog.create(AiCatalogTest.input("test/" + id, AiModelSpec.Kind.CHAT, true)); }

    @Test
    void chainSkipsInactiveFallbacksButKeepsOrder() {
        UUID p = chat("rp"), a = chat("ra"), b = chat("rb"), c = chat("rc");
        catalog.assign(AiSlot.TEACHER, p, List.of(a, b, c), 0.3, null);
        jdbc.update("UPDATE ai_model SET active = false WHERE id = ?", b);
        catalog.invalidate();
        AiPlan plan = router.resolve(AiSlot.TEACHER);
        assertThat(plan.chain()).extracting(AiModelSpec::id).containsExactly(p, a, c);
        assertThat(plan.fallbacks()).extracting(AiModelSpec::id).containsExactly(a, c);
        assertThat(plan.hasFallback()).isTrue();
        assertThat(plan.fallback().id()).isEqualTo(a);
    }

    @Test
    void embeddingHasEmptyFallbacks() {
        UUID e1 = catalog.create(AiCatalogTest.input("test/re1", AiModelSpec.Kind.EMBEDDING, true));
        UUID e2 = catalog.create(AiCatalogTest.input("test/re2", AiModelSpec.Kind.EMBEDDING, true));
        catalog.assign(AiSlot.EMBEDDING, e1, List.of(), 0.0, null);
        jdbc.update("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES ('EMBEDDING', 1, ?)", e2);   // SQL directo: assign() lo rechaza
        catalog.invalidate();
        AiPlan plan = router.resolve(AiSlot.EMBEDDING);
        assertThat(plan.fallbacks()).isEmpty();
        assertThat(plan.chain()).extracting(AiModelSpec::id).containsExactly(e1);
    }

    @Test
    void missingPrimaryIsNotConfigured() {
        assertThatThrownBy(() -> router.resolve(AiSlot.STUDENT)).isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
        UUID p = chat("mp");
        catalog.assign(AiSlot.STUDENT, p, List.of(), 0.3, null);
        jdbc.update("UPDATE ai_model SET active = false WHERE id = ?", p);
        catalog.invalidate();
        assertThatThrownBy(() -> router.resolve(AiSlot.STUDENT)).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
    }
}
