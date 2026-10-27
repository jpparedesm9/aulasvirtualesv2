package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.math.BigDecimal;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/**
 * El conocimiento de un vídeo del servicio (jsonb), sus chunks (bytea) y sus vectores (real[]) van en el respaldo de la institución y
 * vuelven idénticos al restaurar (deuda T1: ninguna prueba cubría estos tipos en el ciclo respaldo → restauración).
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoKnowledgeBackupTest extends VideoServiceFlowSupport {

    static final String EXTERNAL = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";
    static final byte[] HASH = HexFormat.of().parseHex("00ff10" + "ab".repeat(29));

    @Test
    void knowledgeChunksAndEmbeddingsSurviveBackupAndRestore() {
        UUID video = UUID.randomUUID();
        UUID chunk = UUID.randomUUID();
        UUID tenant = t.tenantId();
        tenantSql(jdbc -> {
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, encode_progress, declared_size_bytes,
                                            analysis_status, analysis_arev)
                    VALUES (?, ?, 'VIDEO_SERVICE', ?, 'Clase', 'READY', 100, 1000, 'ready', 1)""", video, tenant, EXTERNAL);
            jdbc.update("""
                    INSERT INTO media_video_knowledge (video_id, tenant_id, analysis_id, arev, language, output_language, duration_sec, summary,
                                                       chapters, concepts, highlights, questions, transcript, markdown, inputs)
                    VALUES (?, ?, 'van_1', 1, 'es', 'es', 600.5, CAST(? AS jsonb), CAST(? AS jsonb), '[]', '[]', '[]',
                            CAST(? AS jsonb), '# Clase', CAST(? AS jsonb))""",
                    video, tenant, "{\"oneLine\":\"Fracciones «equivalentes»\",\"paragraph\":\"p\",\"detailed\":\"d\"}",
                    "[{\"index\":1,\"title\":\"Uno\",\"startSec\":0,\"endSec\":10.25}]", "{\"segments\":[{\"start\":0,\"end\":1.5,\"text\":\"Hola\"}]}",
                    "{\"promptVersion\":\"1.1\"}");
            jdbc.update("""
                    INSERT INTO media_video_chunk (id, tenant_id, video_id, arev, chunk_id, kind, chapter, start_sec, end_sec, text, lang, text_hash)
                    VALUES (?, ?, ?, 1, ?, 'transcript', 1, 0.125, 10.5, 'Hola, fracciones', 'es', ?)""",
                    chunk, tenant, video, EXTERNAL + ":a1:c0001", HASH);
            jdbc.update("""
                    INSERT INTO media_video_chunk_embedding (chunk_id, tenant_id, video_id, model_id, dimensions, vector, norm, text_hash)
                    VALUES (?, ?, ?, 'modelo-test', 3, CAST('{0.6,-0.8,1.5e-3}' AS real[]), 1.0000011, ?)""", chunk, tenant, video, HASH);
        });
        Map<String, Object> knowledgeBefore = knowledgeRow(video);
        Map<String, Object> chunkBefore = chunkRow(chunk);
        Map<String, Object> embeddingBefore = embeddingRow(chunk);

        var job = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(job).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(job, "$.id");
        var detail = api.get(admin, "/api/tenant/backups/" + backupId);
        assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.stats.media_video_knowledge").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.stats.media_video_chunk").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.stats.media_video_chunk_embedding").isEqualTo(1);

        tenantSql(jdbc -> jdbc.update("DELETE FROM media_video WHERE id = ?", video));   // la cascada se lleva conocimiento, chunk y vector
        tenantSql(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM media_video_chunk WHERE video_id = ?", Integer.class, video)).isZero());

        var restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restore).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        assertThat(knowledgeRow(video)).isEqualTo(knowledgeBefore);
        Map<String, Object> chunkAfter = chunkRow(chunk);
        assertThat((byte[]) chunkAfter.remove("text_hash")).isEqualTo(HASH);
        chunkBefore.remove("text_hash");
        assertThat(chunkAfter).isEqualTo(chunkBefore);
        assertThat(((BigDecimal) chunkAfter.get("start_sec"))).isEqualByComparingTo("0.125");
        Map<String, Object> embeddingAfter = embeddingRow(chunk);
        assertThat((byte[]) embeddingAfter.remove("text_hash")).isEqualTo(HASH);
        embeddingBefore.remove("text_hash");
        assertThat(embeddingAfter).isEqualTo(embeddingBefore);
        assertThat(embeddingAfter.get("vector")).isEqualTo("{0.6,-0.8,0.0015}");
    }

    private Map<String, Object> knowledgeRow(UUID video) {
        return row("""
                SELECT tenant_id, analysis_id, arev, language, output_language, duration_sec, summary::text AS summary, chapters::text AS chapters,
                       concepts::text AS concepts, highlights::text AS highlights, questions::text AS questions, transcript::text AS transcript,
                       markdown, inputs::text AS inputs, received_at
                  FROM media_video_knowledge WHERE video_id = ?""", video);
    }

    private Map<String, Object> chunkRow(UUID chunk) {
        return row("SELECT tenant_id, video_id, arev, chunk_id, kind, chapter, start_sec, end_sec, text, lang, text_hash FROM media_video_chunk WHERE id = ?", chunk);
    }

    private Map<String, Object> embeddingRow(UUID chunk) {
        return row("""
                SELECT tenant_id, video_id, model_id, dimensions, vector::text AS vector, norm, text_hash, embedded_at
                  FROM media_video_chunk_embedding WHERE chunk_id = ?""", chunk);
    }

    private Map<String, Object> row(String sql, UUID id) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        tenantSql(jdbc -> out.add(new java.util.HashMap<>(jdbc.queryForMap(sql, id))));
        return out.get(0);
    }
}
