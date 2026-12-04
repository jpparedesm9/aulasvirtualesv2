package cloud.aulasvirtuales.lms.media.internal.documents;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: DocumentJobStore
 *
 * {@code media_document_job}: a global table, so every read or delete on behalf of a caller filters by {@code tenant_id} (null for
 * the platform tests). Each method is one statement, so none needs an enclosing transaction.
 */
@Component
public class DocumentJobStore {

    static final String COLUMNS = "id, tenant_id, reference, filename, content_type, size_bytes, ocr, status, remote_id, remote_deleted, "
            + "pages, scanned_pages, image_count, warnings::text AS warnings, error_code, error_message, storage_prefix, failures, "
            + "created_at, submitted_at, finished_at";

    private static final String OF_TENANT = " tenant_id IS NOT DISTINCT FROM CAST(? AS uuid)";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    DocumentJobStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    void insert(UUID id, UUID tenantId, String reference, String filename, String contentType, long sizeBytes, boolean ocr,
                String storagePrefix) {
        jdbc.update("INSERT INTO media_document_job (id, tenant_id, reference, filename, content_type, size_bytes, ocr, status, "
                        + "storage_prefix) VALUES (?, ?, ?, ?, ?, ?, ?, 'SUBMITTING', ?)",
                id, tenantId, reference, filename, contentType, sizeBytes, ocr, storagePrefix);
    }

    /** Returns false if the row is gone or no longer being submitted. */
    boolean setRemoteId(UUID id, String remoteId) {
        return jdbc.update("UPDATE media_document_job SET remote_id = ?, updated_at = now() WHERE id = ? AND status = 'SUBMITTING'",
                remoteId, id) == 1;
    }

    /** Returns false if the row is gone or no longer being submitted. */
    boolean markProcessing(UUID id, Duration firstCheck) {
        return jdbc.update("UPDATE media_document_job SET status = 'PROCESSING', submitted_at = now(), "
                + "next_check_at = now() + make_interval(secs => ?), updated_at = now() WHERE id = ? AND status = 'SUBMITTING'",
                (double) firstCheck.toSeconds(), id) == 1;
    }

    /** Failure while submitting. */
    void markSubmitFailed(UUID id, String errorCode, String errorMessage, boolean remoteDeleted) {
        jdbc.update("UPDATE media_document_job SET status = 'FAILED', error_code = ?, error_message = ?, remote_deleted = ?, "
                        + "next_check_at = NULL, finished_at = now(), updated_at = now() WHERE id = ? AND status = 'SUBMITTING'",
                errorCode, errorMessage, remoteDeleted, id);
    }

    /**
     * Function: markDue
     *
     * Brings forward the next check of a conversion being processed (a webhook arrived).
     *
     * Parameters:
     *
     *    remoteId - Document id on the service.
     *
     * Returns:
     *
     *    Rows touched; 0 if no conversion is waiting for that document.
     */
    public int markDue(String remoteId) {
        return jdbc.update("UPDATE media_document_job SET next_check_at = now(), updated_at = now() "
                + "WHERE remote_id = ? AND status = 'PROCESSING'", remoteId);
    }

    Optional<DocumentJob> find(UUID id, UUID tenantId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM media_document_job WHERE id = ? AND" + OF_TENANT, this::map, id, tenantId)
                .stream().findFirst();
    }

    List<DocumentJob> list(UUID tenantId, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM media_document_job WHERE" + OF_TENANT + " ORDER BY created_at DESC, id LIMIT ?",
                this::map, tenantId, Math.clamp(limit, 1, 200));
    }

    void delete(UUID id, UUID tenantId) {
        jdbc.update("DELETE FROM media_document_job WHERE id = ? AND" + OF_TENANT, id, tenantId);
    }

    /** Whether the row exists, whatever its tenant: only for the collector, which already holds it. */
    boolean exists(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM media_document_job WHERE id = ?)", Boolean.class, id));
    }

    /**
     * Function: lease
     *
     * Takes up to five due jobs for ten minutes; the ones another instance is taking are skipped. Their {@code next_check_at}
     * becomes null while held.
     *
     * Parameters:
     *
     *    token - Identifies this round; every later write requires it.
     */
    List<DocumentJob> lease(UUID token) {
        return jdbc.query("UPDATE media_document_job SET lease_until = now() + interval '10 minutes', lease_token = ?, "
                + "next_check_at = NULL, updated_at = now() WHERE id IN (SELECT id FROM media_document_job WHERE status = 'PROCESSING' "
                + "AND (next_check_at IS NULL OR next_check_at <= now()) AND (lease_until IS NULL OR lease_until < now()) "
                + "ORDER BY next_check_at NULLS FIRST LIMIT 5 FOR UPDATE SKIP LOCKED) RETURNING " + COLUMNS, this::map, token);
    }

    /** Extends the lease; false if it is no longer ours. */
    boolean renewLease(UUID id, UUID token) {
        return jdbc.update("UPDATE media_document_job SET lease_until = now() + interval '10 minutes' "
                + "WHERE id = ? AND lease_token = ? AND status = 'PROCESSING'", id, token) == 1;
    }

    /** Releases the job until later; a check brought forward by a webhook meanwhile stays. */
    void reschedule(UUID id, UUID token, Duration delay, int failures) {
        jdbc.update("UPDATE media_document_job SET next_check_at = COALESCE(next_check_at, now() + make_interval(secs => ?)), "
                + "failures = ?, lease_token = NULL, lease_until = NULL, updated_at = now() WHERE id = ? AND lease_token = ?",
                (double) delay.toSeconds(), failures, id, token);
    }

    boolean markReady(UUID id, UUID token, int pages, Integer scannedPages, int imageCount, long outputBytes, List<String> warnings) {
        return jdbc.update("UPDATE media_document_job SET status = 'READY', pages = ?, scanned_pages = ?, image_count = ?, "
                + "output_bytes = ?, warnings = CAST(? AS jsonb), next_check_at = NULL, lease_token = NULL, lease_until = NULL, "
                + "finished_at = now(), updated_at = now() WHERE id = ? AND lease_token = ? AND status = 'PROCESSING'",
                pages, scannedPages, imageCount, outputBytes, mapper.writeValueAsString(warnings), id, token) == 1;
    }

    boolean markFailed(UUID id, UUID token, String errorCode, String errorMessage) {
        return jdbc.update("UPDATE media_document_job SET status = 'FAILED', error_code = ?, error_message = ?, next_check_at = NULL, "
                + "lease_token = NULL, lease_until = NULL, finished_at = now(), updated_at = now() "
                + "WHERE id = ? AND lease_token = ? AND status = 'PROCESSING'", errorCode, errorMessage, id, token) == 1;
    }

    void setRemoteDeleted(UUID id) {
        jdbc.update("UPDATE media_document_job SET remote_deleted = true, updated_at = now() WHERE id = ?", id);
    }

    /** Submissions left halfway (the process died): failed in one statement, so only one instance gets each. */
    List<DocumentJob> failInterruptedSubmissions() {
        return jdbc.query("UPDATE media_document_job SET status = 'FAILED', error_code = 'SUBMIT_INTERRUPTED', finished_at = now(), "
                + "updated_at = now() WHERE status = 'SUBMITTING' AND created_at < now() - interval '15 minutes' RETURNING " + COLUMNS,
                this::map);
    }

    List<UUID> platformTestsOlderThan(Duration age) {
        return jdbc.queryForList("SELECT id FROM media_document_job WHERE tenant_id IS NULL "
                + "AND created_at < now() - make_interval(secs => ?) ORDER BY created_at LIMIT 100", UUID.class, (double) age.toSeconds());
    }

    DocumentJob map(ResultSet rs, int row) throws SQLException {
        return new DocumentJob(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("reference"),
                rs.getString("filename"), rs.getString("content_type"), rs.getLong("size_bytes"), rs.getBoolean("ocr"),
                rs.getString("status"), rs.getString("remote_id"), rs.getBoolean("remote_deleted"), rs.getObject("pages", Integer.class),
                rs.getObject("scanned_pages", Integer.class), rs.getObject("image_count", Integer.class), strings(rs.getString("warnings")),
                rs.getString("error_code"), rs.getString("error_message"), rs.getString("storage_prefix"), rs.getInt("failures"),
                instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("submitted_at")), instant(rs.getTimestamp("finished_at")));
    }

    private List<String> strings(String json) {
        if (json == null) return List.of();
        List<String> out = new ArrayList<>();
        mapper.readTree(json).forEach(n -> out.add(n.asString("")));
        return List.copyOf(out);
    }

    private static Instant instant(Timestamp t) { return t == null ? null : t.toInstant(); }
}
