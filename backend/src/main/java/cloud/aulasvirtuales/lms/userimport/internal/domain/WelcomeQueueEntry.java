package cloud.aulasvirtuales.lms.userimport.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Bienvenida pendiente de entregar a una cuenta; un planificador la entrega al ritmo configurado. */
@Entity
@Table(name = "welcome_queue")
public class WelcomeQueueEntry {
    public enum Status { PENDING, DELIVERED, SKIPPED, FAILED }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "job_id") private UUID jobId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.PENDING;
    @Column(nullable = false) private int attempts;
    @Column(name = "last_error") private String lastError;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "delivered_at") private Instant deliveredAt;

    protected WelcomeQueueEntry() { }

    public WelcomeQueueEntry(UUID userId, UUID jobId) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.jobId = jobId;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public UUID getJobId() { return jobId; }
    public Status getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public String getLastError() { return lastError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getDeliveredAt() { return deliveredAt; }

    public void markDelivered() { this.status = Status.DELIVERED; this.deliveredAt = Instant.now(); this.lastError = null; }
    public void markSkipped() { this.status = Status.SKIPPED; this.deliveredAt = Instant.now(); }
    /** Anota un intento fallido: sigue pendiente hasta agotar {@code maxAttempts}, entonces queda en FAILED. */
    public void markAttemptFailed(String error, int maxAttempts) {
        this.attempts++;
        this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), 500));
        if (attempts >= maxAttempts) this.status = Status.FAILED;
    }
}
