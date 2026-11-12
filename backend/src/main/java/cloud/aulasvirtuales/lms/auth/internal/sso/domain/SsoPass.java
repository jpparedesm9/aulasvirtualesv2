package cloud.aulasvirtuales.lms.auth.internal.sso.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Pase de un solo uso que lleva la sesión del regreso central a la institución. Tabla global sin RLS; el pase se guarda hasheado. */
@Entity
@Table(name = "sso_pass")
public class SsoPass {
    @Id @Column(name = "pass_hash") private String passHash;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "binding_hash", nullable = false) private String bindingHash;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;
    @Column(name = "used_at") private Instant usedAt;

    protected SsoPass() { }

    public SsoPass(String passHash, UUID tenantId, UUID userId, String bindingHash, Instant expiresAt) {
        this.passHash = passHash;
        this.tenantId = tenantId;
        this.userId = userId;
        this.bindingHash = bindingHash;
        this.expiresAt = expiresAt;
    }

    public String getPassHash() { return passHash; }
    public UUID getTenantId() { return tenantId; }
    public UUID getUserId() { return userId; }
    public String getBindingHash() { return bindingHash; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getUsedAt() { return usedAt; }
}
