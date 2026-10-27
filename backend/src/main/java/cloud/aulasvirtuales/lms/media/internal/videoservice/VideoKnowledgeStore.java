package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Conocimiento de cada vídeo ({@code media_video_knowledge}, una fila por vídeo, RLS forzada). La transacción JPA lleva
 * {@code app.tenant_id} a la conexión: la escritura exige la del llamador ({@link Propagation#MANDATORY}, la de la ingesta), las
 * lecturas abren una de solo lectura si no hay ninguna. Otra institución nunca ve la fila.
 */
@Component
public class VideoKnowledgeStore {

    private static final String UPSERT = """
            INSERT INTO media_video_knowledge (video_id, tenant_id, analysis_id, arev, language, output_language, duration_sec, summary, chapters,
                                               concepts, highlights, questions, transcript, markdown, inputs, received_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb),
                    CAST(? AS jsonb), ?, CAST(? AS jsonb), now())
            ON CONFLICT (video_id) DO UPDATE
               SET analysis_id = EXCLUDED.analysis_id, arev = EXCLUDED.arev, language = EXCLUDED.language,
                   output_language = EXCLUDED.output_language, duration_sec = EXCLUDED.duration_sec, summary = EXCLUDED.summary,
                   chapters = EXCLUDED.chapters, concepts = EXCLUDED.concepts, highlights = EXCLUDED.highlights,
                   questions = EXCLUDED.questions, transcript = EXCLUDED.transcript, markdown = EXCLUDED.markdown,
                   inputs = EXCLUDED.inputs, received_at = EXCLUDED.received_at""";

    private static final String FIND = """
            SELECT k.analysis_id, v.external_id, k.arev, k.language, k.output_language, k.duration_sec, k.summary::text AS summary,
                   k.chapters::text AS chapters, k.concepts::text AS concepts, k.highlights::text AS highlights,
                   k.questions::text AS questions, k.transcript::text AS transcript, k.inputs::text AS inputs
              FROM media_video_knowledge k JOIN media_video v ON v.id = k.video_id
             WHERE k.video_id = ?""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public VideoKnowledgeStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** Sustituye entera la fila del vídeo (o la crea). {@code markdown} puede ser null. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void upsert(UUID videoId, UUID tenantId, KnowledgeDoc doc, String markdown) {
        jdbc.update(UPSERT, videoId, tenantId, doc.analysisId(), doc.arev(), doc.language(), doc.outputLanguage(),
                BigDecimal.valueOf(doc.durationSec()), json(doc.summary()), json(doc.chapters()), json(doc.concepts()), json(doc.highlights()),
                json(doc.questions()), json(doc.transcript()), markdown, doc.inputs() == null ? null : json(doc.inputs()));
    }

    /** Conocimiento del vídeo, si la institución actual lo tiene. */
    @Transactional(readOnly = true)
    public Optional<KnowledgeDoc> find(UUID videoId) {
        List<KnowledgeDoc> rows = jdbc.query(FIND, (rs, i) -> new KnowledgeDoc(rs.getString("analysis_id"), rs.getString("external_id"),
                rs.getInt("arev"), rs.getString("language"), rs.getString("output_language"), rs.getBigDecimal("duration_sec").doubleValue(),
                tree(rs.getString("summary")), tree(rs.getString("chapters")), tree(rs.getString("concepts")), tree(rs.getString("highlights")),
                tree(rs.getString("questions")), tree(rs.getString("transcript")), tree(rs.getString("inputs"))), videoId);
        return rows.stream().findFirst();
    }

    @Transactional(readOnly = true)
    public boolean hasKnowledge(UUID videoId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM media_video_knowledge WHERE video_id = ?)", Boolean.class, videoId));
    }

    /** De esos vídeos, los que tienen conocimiento en la institución actual (una sola consulta; {@code tenant_id} explícito, no solo RLS). */
    @Transactional(readOnly = true)
    public Set<UUID> withKnowledge(Collection<UUID> videoIds) {
        if (videoIds.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.queryForList("SELECT video_id FROM media_video_knowledge WHERE tenant_id = ? AND video_id = ANY(CAST(? AS uuid[]))",
                UUID.class, TenantContext.require(), videoIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"))));
    }

    /** ¿Guarda el conocimiento del vídeo su Markdown? (sin leerlo). */
    @Transactional(readOnly = true)
    public boolean hasMarkdown(UUID videoId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM media_video_knowledge WHERE video_id = ? AND markdown IS NOT NULL)",
                Boolean.class, videoId));
    }

    /** Markdown del análisis ({@code knowledge.md}), si lo hay. Se descarga, nunca se renderiza (spec §7.8). */
    @Transactional(readOnly = true)
    public Optional<String> markdown(UUID videoId) {
        return jdbc.queryForList("SELECT markdown FROM media_video_knowledge WHERE video_id = ? AND markdown IS NOT NULL", String.class, videoId)
                .stream().findFirst();
    }

    private String json(JsonNode n) { return mapper.writeValueAsString(n); }

    private JsonNode tree(String s) { return s == null ? null : mapper.readTree(s); }
}
