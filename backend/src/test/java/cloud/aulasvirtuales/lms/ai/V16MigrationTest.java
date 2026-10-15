package cloud.aulasvirtuales.lms.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** V16: catálogo sembrado inactivo, tres asignaciones vacías, tablas de cupo, caché y uso. */
class V16MigrationTest extends AbstractIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    void createsTablesAndSeeds() {
        List<String> tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_name LIKE 'ai\\_%' ORDER BY 1""", String.class);
        assertThat(tables).containsExactly("ai_assignment", "ai_assignment_model", "ai_call", "ai_chat_cache", "ai_embedding_cache", "ai_lease", "ai_model");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_model WHERE active", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_model", Integer.class)).isEqualTo(11);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_model WHERE kind = 'EMBEDDING'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT slot FROM ai_assignment ORDER BY slot", String.class)).containsExactly("EMBEDDING", "STUDENT", "TEACHER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_assignment WHERE primary_model_id IS NOT NULL", Integer.class)).isZero();

        Map<String, Object> cache = jdbc.queryForMap(
                "SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = 'public.ai_chat_cache'::regclass");
        assertThat(cache.get("relrowsecurity")).isEqualTo(true);
        assertThat(cache.get("relforcerowsecurity")).isEqualTo(true);
        Map<String, Object> call = jdbc.queryForMap("SELECT relrowsecurity FROM pg_class WHERE oid = 'public.ai_call'::regclass");
        assertThat(call.get("relrowsecurity")).isEqualTo(false);
    }

    @Test
    void chainRejectsSameModelTwiceAndPositionOutOfRange() {
        String model = jdbc.queryForObject("SELECT id::text FROM ai_model WHERE model_id = 'BAAI/bge-m3'", String.class);
        try {
            jdbc.update("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES ('EMBEDDING', 1, ?::uuid)", model);
            assertThatThrownBy(() -> jdbc.update("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES ('EMBEDDING', 2, ?::uuid)", model))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES ('EMBEDDING', 5, ?::uuid)", model))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbc.update("DELETE FROM ai_assignment_model");
        }
    }
}
