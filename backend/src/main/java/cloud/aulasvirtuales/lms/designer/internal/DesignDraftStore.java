package cloud.aulasvirtuales.lms.designer.internal;

import cloud.aulasvirtuales.lms.designer.internal.DesignViews.Brief;
import cloud.aulasvirtuales.lms.designer.internal.DesignViews.SourceView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: DesignDraftStore
 *
 * Persistence of the unit design drafts ({@code unit_design}) and of their sources ({@code unit_design_source}). Both tables
 * are RLS-scoped: every query only sees the institution in the {@link TenantContext}. It checks no permission: {@link DesignAccess}
 * does that before.
 */
@Component
@Transactional
public class DesignDraftStore {

    /**
     * Class: Row
     *
     * A unit's draft row. {@code briefSavedAt} is null when the row exists only because a source was added.
     */
    public record Row(UUID sectionId, UUID courseId, Brief brief, Instant briefSavedAt, Instant updatedAt) {
        public boolean saved() { return briefSavedAt != null; }
    }

    /** Most level suggestions returned for a course. */
    static final int MAX_LEVEL_SUGGESTIONS = 8;
    /** Most sources a unit's draft can have (spec §5.4). */
    static final int MAX_SOURCES = 5;

    private final JdbcClient jdbc;

    public DesignDraftStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Function: find
     *
     * The draft row of the unit, if any.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     */
    @Transactional(readOnly = true)
    public Optional<Row> find(UUID sectionId) {
        return jdbc.sql("""
                SELECT section_id, course_id, objective, duration_weeks, level, language, tone, blocks, brief_saved_at, updated_at
                FROM unit_design WHERE section_id = :section""")
                .param("section", sectionId).query((rs, n) -> new Row(rs.getObject("section_id", UUID.class),
                        rs.getObject("course_id", UUID.class), brief(rs), instant(rs, "brief_saved_at"), instant(rs, "updated_at")))
                .optional();
    }

    /**
     * Function: upsertBrief
     *
     * Creates the unit's draft or replaces its six fields, and marks it as saved ({@code brief_saved_at = now()}).
     *
     * Parameters:
     *
     *    sectionId - The unit.
     *    courseId  - The unit's course.
     *    b         - The six fields, already validated and trimmed.
     *    actor     - Who saved it.
     */
    public void upsertBrief(UUID sectionId, UUID courseId, Brief b, UUID actor) {
        jdbc.sql("""
                INSERT INTO unit_design (section_id, tenant_id, course_id, objective, duration_weeks, level, language, tone, blocks,
                                         brief_saved_at, updated_by)
                VALUES (:section, :tenant, :course, :objective, :weeks, :level, :language, :tone, CAST(:blocks AS text[]), now(), :actor)
                ON CONFLICT (section_id) DO UPDATE SET objective = EXCLUDED.objective, duration_weeks = EXCLUDED.duration_weeks,
                    level = EXCLUDED.level, language = EXCLUDED.language, tone = EXCLUDED.tone, blocks = EXCLUDED.blocks,
                    brief_saved_at = now(), updated_at = now(), updated_by = EXCLUDED.updated_by""")
                .param("section", sectionId).param("tenant", TenantContext.require()).param("course", courseId)
                .param("objective", b.objective()).param("weeks", b.durationWeeks()).param("level", b.level())
                .param("language", b.language()).param("tone", b.tone()).param("blocks", b.blocks().toArray(String[]::new))
                .param("actor", actor).update();
    }

    /**
     * Function: latestSavedBrief
     *
     * The six fields of the most recently saved draft of the course; rows never saved do not count.
     *
     * Parameters:
     *
     *    courseId - The course.
     */
    @Transactional(readOnly = true)
    public Optional<Brief> latestSavedBrief(UUID courseId) {
        return jdbc.sql("""
                SELECT objective, duration_weeks, level, language, tone, blocks FROM unit_design
                WHERE course_id = :course AND brief_saved_at IS NOT NULL
                ORDER BY brief_saved_at DESC, section_id LIMIT 1""")
                .param("course", courseId).query((rs, n) -> brief(rs)).optional();
    }

    /**
     * Function: levelsOfSavedBriefs
     *
     * The levels used in the saved drafts of the course: distinct, not empty, most recently saved first, at most
     * {@link #MAX_LEVEL_SUGGESTIONS}.
     *
     * Parameters:
     *
     *    courseId - The course.
     */
    @Transactional(readOnly = true)
    public List<String> levelsOfSavedBriefs(UUID courseId) {
        return jdbc.sql("""
                SELECT level FROM unit_design
                WHERE course_id = :course AND brief_saved_at IS NOT NULL AND level <> ''
                GROUP BY level ORDER BY max(brief_saved_at) DESC, level LIMIT :max""")
                .param("course", courseId).param("max", MAX_LEVEL_SUGGESTIONS).query(String.class).list();
    }

    /**
     * Function: addSource
     *
     * Adds a pasted-text source to the unit's draft, all in one transaction: creates the draft row if the unit has none (with
     * {@code rowIfNew} and {@code brief_saved_at} null, so it does not count as saved), locks that row so concurrent adds of the same
     * unit run one after the other, and rejects the source when the unit already has {@link #MAX_SOURCES}.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     *    courseId  - The unit's course.
     *    rowIfNew  - The six fields of the row to create when the unit has no draft: what the read would have returned.
     *    title     - The title, already validated and trimmed.
     *    body      - The text, already validated and trimmed.
     *    actor     - Who adds it.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} (422) with {@code field = sources} when the unit already has five sources.
     */
    public void addSource(UUID sectionId, UUID courseId, Brief rowIfNew, String title, String body, UUID actor) {
        UUID tenant = TenantContext.require();
        jdbc.sql("""
                INSERT INTO unit_design (section_id, tenant_id, course_id, objective, duration_weeks, level, language, tone, blocks, updated_by)
                VALUES (:section, :tenant, :course, :objective, :weeks, :level, :language, :tone, CAST(:blocks AS text[]), :actor)
                ON CONFLICT (section_id) DO NOTHING""")
                .param("section", sectionId).param("tenant", tenant).param("course", courseId)
                .param("objective", rowIfNew.objective()).param("weeks", rowIfNew.durationWeeks()).param("level", rowIfNew.level())
                .param("language", rowIfNew.language()).param("tone", rowIfNew.tone())
                .param("blocks", rowIfNew.blocks().toArray(String[]::new)).param("actor", actor).update();
        // Serializes the adds of the same unit: the count below cannot be raced past the limit.
        jdbc.sql("SELECT section_id FROM unit_design WHERE section_id = :section FOR UPDATE").param("section", sectionId)
                .query(UUID.class).single();
        int count = jdbc.sql("SELECT count(*) FROM unit_design_source WHERE section_id = :section").param("section", sectionId)
                .query(Integer.class).single();
        if (count >= MAX_SOURCES) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "sources");
        jdbc.sql("""
                INSERT INTO unit_design_source (id, tenant_id, section_id, kind, title, body, created_by)
                VALUES (:id, :tenant, :section, 'TEXT', :title, :body, :actor)""")
                .param("id", UUID.randomUUID()).param("tenant", tenant).param("section", sectionId).param("title", title)
                .param("body", body).param("actor", actor).update();
    }

    /**
     * Function: removeSource
     *
     * Deletes a source of the unit's draft.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     *    sourceId  - The source.
     *
     * Returns:
     *
     *    Whether the source existed and belonged to that unit.
     */
    public boolean removeSource(UUID sectionId, UUID sourceId) {
        return jdbc.sql("DELETE FROM unit_design_source WHERE id = :id AND section_id = :section")
                .param("id", sourceId).param("section", sectionId).update() == 1;
    }

    /**
     * Function: sources
     *
     * The sources of the unit's draft in the order they were added, with their word count computed in SQL (the text never leaves the
     * database here). A word is any run of non-whitespace characters ({@code \S+}): runs of spaces, newlines and tabs separate words,
     * and an emoji or any other symbol counts as a word of its own when surrounded by whitespace. This is the only place words are
     * counted, so every read agrees.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     */
    @Transactional(readOnly = true)
    public List<SourceView> sources(UUID sectionId) {
        return jdbc.sql("""
                SELECT id, kind, title, (SELECT count(*) FROM regexp_matches(body, '\\S+', 'g'))::int AS words
                FROM unit_design_source WHERE section_id = :section ORDER BY created_at, id""")
                .param("section", sectionId)
                .query((rs, n) -> new SourceView(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("title"),
                        rs.getInt("words")))
                .list();
    }

    private static Brief brief(ResultSet rs) throws SQLException {
        Array blocks = rs.getArray("blocks");
        return new Brief(rs.getString("objective"), rs.getInt("duration_weeks"), rs.getString("level"), rs.getString("language"),
                rs.getString("tone"), Arrays.asList((String[]) blocks.getArray()));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
