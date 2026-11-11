package cloud.aulasvirtuales.lms.userimport.internal.domain;

import jakarta.persistence.*;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

/** Una fila de datos del CSV de un trabajo, con el resultado que tuvo al procesarla. */
@Entity
@Table(name = "user_import_row")
public class UserImportRow {
    public enum Status { PENDING, DONE, ERROR }
    public enum Outcome { CREATED, EXISTING, ERROR }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "job_id", nullable = false) private UUID jobId;
    @Column(nullable = false) private int line;
    @Column(name = "email_key", nullable = false) private String emailKey;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> payload = new HashMap<>();
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.PENDING;
    @Enumerated(EnumType.STRING) private Outcome outcome;
    private String reason;
    private String note;
    @Column(name = "user_id") private UUID userId;
    private String username;

    protected UserImportRow() { }

    public UserImportRow(UUID jobId, int line, String emailKey, Map<String, Object> payload) {
        this.id = UUID.randomUUID();
        this.jobId = jobId;
        this.line = line;
        this.emailKey = emailKey;
        this.payload = new HashMap<>(payload);
    }

    public UUID getId() { return id; }
    public UUID getJobId() { return jobId; }
    public int getLine() { return line; }
    public String getEmailKey() { return emailKey; }
    public Map<String, Object> getPayload() { return payload; }
    public Status getStatus() { return status; }
    public Outcome getOutcome() { return outcome; }
    public String getReason() { return reason; }
    public String getNote() { return note; }
    public UUID getUserId() { return userId; }
    public String getUsername() { return username; }

    /** Anota la cuenta de la persona (creada o existente) en una fila que sigue pendiente de sus asignaciones. */
    public void assignAccount(Outcome outcome, UUID userId, String username) {
        this.outcome = outcome;
        this.userId = userId;
        this.username = username;
    }

    /** Cierra la fila con su resultado; el motivo solo tiene sentido en un error, la nota es un aviso opcional. */
    public void resolve(Outcome outcome, String reason, String note, UUID userId, String username) {
        this.outcome = outcome;
        this.status = outcome == Outcome.ERROR ? Status.ERROR : Status.DONE;
        this.reason = reason;
        this.note = note;
        this.userId = userId;
        this.username = username;
    }
}
