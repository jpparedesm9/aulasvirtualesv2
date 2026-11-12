package cloud.aulasvirtuales.lms.auth.internal.sso.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Vínculo de una cuenta con su identidad en Google ({@code sub}) o Microsoft ({@code tid:oid}). */
@Entity
@Table(name = "user_external_identity")
public class ExternalIdentity {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(nullable = false) private String provider;
    @Column(nullable = false) private String subject;
    @Column(name = "email_at_link", nullable = false) private String emailAtLink;
    @Column(name = "linked_at", nullable = false, updatable = false) private Instant linkedAt = Instant.now();
    @Column(name = "last_used_at") private Instant lastUsedAt;

    protected ExternalIdentity() { }

    public ExternalIdentity(UUID userId, String provider, String subject, String emailAtLink) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.provider = provider;
        this.subject = subject;
        this.emailAtLink = emailAtLink;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getProvider() { return provider; }
    public String getSubject() { return subject; }
    public String getEmailAtLink() { return emailAtLink; }
    public Instant getLinkedAt() { return linkedAt; }
    public Instant getLastUsedAt() { return lastUsedAt; }
    public void markUsed(Instant now) { this.lastUsedAt = now; }
}
