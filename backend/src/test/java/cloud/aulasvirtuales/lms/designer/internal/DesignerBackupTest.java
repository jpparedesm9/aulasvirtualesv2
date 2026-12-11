package cloud.aulasvirtuales.lms.designer.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.designer.DesignerTestSupport;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: DesignerBackupTest
 *
 * The institution backup round trip with the class designer data: a draft and its pasted-text source are backed up, lost, and come
 * back with the restore, saved state and text included.
 */
@Import(DesignerBackupTest.MemoryStorage.class)
class DesignerBackupTest extends DesignerTestSupport {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Test
    void restoreBringsBackTheDraftAndItsSources() {
        assertThat(putDesign(teacher, sectionId, brief("Respaldado", 4, "Medio", "en", "FORMAL"))).hasStatusOk();
        assertThat(api.post(teacher, design(sectionId) + "/sources", "{\"title\":\"Guía\",\"body\":\"Texto respaldado\"}")).hasStatus(201);

        MvcTestResult backup = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(backup).hasStatus(202);
        assertThat(backup).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(backup, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + backupId)).hasStatusOk()
                .bodyJson().extractingPath("$.stats.unit_design_source").isEqualTo(1);

        // the cascade takes the source with the draft
        tenantSql(j -> j.update("DELETE FROM unit_design WHERE section_id = ?::uuid", sectionId));
        assertThat(rows("SELECT count(*) FROM unit_design_source")).isZero();

        MvcTestResult restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore",
                "{\"confirm\":\"%s\"}".formatted(main.tenant().slug()));
        assertThat(restore).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        assertThat(rows("SELECT count(*) FROM unit_design WHERE brief_saved_at IS NOT NULL AND objective = 'Respaldado'")).isEqualTo(1);
        List<Map<String, Object>> sources = query("SELECT title, body, kind FROM unit_design_source");
        assertThat(sources).containsExactly(Map.of("title", "Guía", "body", "Texto respaldado", "kind", "TEXT"));
    }

    private int rows(String sql) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class));
        return out[0];
    }

    private List<Map<String, Object>> query(String sql) {
        @SuppressWarnings("unchecked") List<Map<String, Object>>[] out = new List[1];
        tenantSql(j -> out[0] = j.queryForList(sql));
        return out[0];
    }
}
