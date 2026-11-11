package cloud.aulasvirtuales.lms.userimport.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Trabajo de carga masiva de usuarios: uno activo (PENDING o RUNNING) por institución. */
@Entity
@Table(name = "user_import_job")
public class UserImportJob {
    public enum Status { PENDING, RUNNING, COMPLETED, FAILED }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.PENDING;
    @Column(name = "send_welcome", nullable = false) private boolean sendWelcome;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_by_locale") private String createdByLocale;
    @Column(name = "total_rows", nullable = false) private int totalRows;
    @Column(name = "total_people", nullable = false) private int totalPeople;
    @Column(name = "processed_people", nullable = false) private int processedPeople;
    @Column(name = "created_count", nullable = false) private int createdCount;
    @Column(name = "existing_count", nullable = false) private int existingCount;
    @Column(name = "error_rows", nullable = false) private int errorRows;
    private String error;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "started_at") private Instant startedAt;
    @Column(name = "finished_at") private Instant finishedAt;

    protected UserImportJob() { }

    public UserImportJob(boolean sendWelcome, UUID createdBy, String createdByLocale, int totalRows, int totalPeople) {
        this.id = UUID.randomUUID();
        this.sendWelcome = sendWelcome;
        this.createdBy = createdBy;
        this.createdByLocale = createdByLocale;
        this.totalRows = totalRows;
        this.totalPeople = totalPeople;
    }

    public UUID getId() { return id; }
    public Status getStatus() { return status; }
    public boolean isSendWelcome() { return sendWelcome; }
    public UUID getCreatedBy() { return createdBy; }
    public String getCreatedByLocale() { return createdByLocale; }
    public int getTotalRows() { return totalRows; }
    public int getTotalPeople() { return totalPeople; }
    public int getProcessedPeople() { return processedPeople; }
    public int getCreatedCount() { return createdCount; }
    public int getExistingCount() { return existingCount; }
    public int getErrorRows() { return errorRows; }
    public String getError() { return error; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }

    public void markStarted() { this.status = Status.RUNNING; this.startedAt = Instant.now(); }
    public void setCounters(int processedPeople, int createdCount, int existingCount, int errorRows) {
        this.processedPeople = processedPeople;
        this.createdCount = createdCount;
        this.existingCount = existingCount;
        this.errorRows = errorRows;
    }
    /** Suma a los contadores (el llamador tiene bloqueado el trabajo: los pasos de dos réplicas no se pisan). */
    public void addCounts(int processedPeople, int createdCount, int existingCount, int errorRows) {
        setCounters(this.processedPeople + processedPeople, this.createdCount + createdCount, this.existingCount + existingCount,
                this.errorRows + errorRows);
    }
    public boolean isActive() { return status == Status.PENDING || status == Status.RUNNING; }
    public void markCompleted() { this.status = Status.COMPLETED; this.finishedAt = Instant.now(); }
    public void markFailed(String error) {
        this.status = Status.FAILED;
        this.finishedAt = Instant.now();
        this.error = error == null ? null : error.substring(0, Math.min(error.length(), 500));
    }
}
