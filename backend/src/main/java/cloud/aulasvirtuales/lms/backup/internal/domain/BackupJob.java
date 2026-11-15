package cloud.aulasvirtuales.lms.backup.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

/** Operación de respaldo (BACKUP), restauración (RESTORE) o importación de un respaldo externo (IMPORT). */
@Entity
@Table(name = "backup_job")
public class BackupJob {
    public enum Kind { BACKUP, RESTORE, IMPORT }
    public enum Trigger { MANUAL, SCHEDULED, PRE_RESTORE }
    public enum Status { AWAITING_UPLOAD, PENDING, RUNNING, COMPLETED, FAILED }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Kind kind;
    @Enumerated(EnumType.STRING) @Column(name = "trigger", nullable = false) private Trigger trigger = Trigger.MANUAL;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status;
    @Column(name = "include_files", nullable = false) private boolean includeFiles;
    @Column(name = "storage_key") private String storageKey;
    private String filename;
    @Column(name = "size_bytes") private Long sizeBytes;
    private String sha256;
    @Column(name = "source_job_id") private UUID sourceJobId;
    @Column(name = "schema_version") private String schemaVersion;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> stats = new HashMap<>();
    private String error;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "started_at") private Instant startedAt;
    @Column(name = "finished_at") private Instant finishedAt;

    protected BackupJob() { }

    public BackupJob(Kind kind, Trigger trigger, Status status, boolean includeFiles, UUID createdBy) {
        this.id = UUID.randomUUID();
        this.kind = kind;
        this.trigger = trigger;
        this.status = status;
        this.includeFiles = includeFiles;
        this.createdBy = createdBy;
    }

    public UUID getId() { return id; }
    public Kind getKind() { return kind; }
    public Trigger getTrigger() { return trigger; }
    public Status getStatus() { return status; }
    public boolean isIncludeFiles() { return includeFiles; }
    public String getStorageKey() { return storageKey; }
    public String getFilename() { return filename; }
    public Long getSizeBytes() { return sizeBytes; }
    public String getSha256() { return sha256; }
    public UUID getSourceJobId() { return sourceJobId; }
    public String getSchemaVersion() { return schemaVersion; }
    public Map<String, Object> getStats() { return stats; }
    public String getError() { return error; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }

    public void setStatus(Status status) { this.status = status; }
    public void setStorage(String key, String filename) { this.storageKey = key; this.filename = filename; }
    public void setSourceJobId(UUID sourceJobId) { this.sourceJobId = sourceJobId; }
    public void markStarted() { this.status = Status.RUNNING; this.startedAt = Instant.now(); }
    public void markCompleted(Long size, String sha256, String schemaVersion, Map<String, Object> stats) {
        this.status = Status.COMPLETED;
        this.finishedAt = Instant.now();
        if (size != null) this.sizeBytes = size;
        if (sha256 != null) this.sha256 = sha256;
        if (schemaVersion != null) this.schemaVersion = schemaVersion;
        if (stats != null) this.stats = new HashMap<>(stats);
        this.error = null;
    }
    /** El respaldo se guardó sin los archivos pedidos (no cabían en el tope): la ficha no debe decir «con archivos». */
    public void markFilesExcluded() { this.includeFiles = false; }
    public void markFailed(String error) {
        this.status = Status.FAILED;
        this.finishedAt = Instant.now();
        this.error = error == null ? null : error.substring(0, Math.min(error.length(), 500));
    }
}
