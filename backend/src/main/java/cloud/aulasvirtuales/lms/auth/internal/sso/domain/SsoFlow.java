package cloud.aulasvirtuales.lms.auth.internal.sso.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Flujo de inicio de sesión en curso. Tabla global sin RLS (el regreso central no tiene institución en contexto), por eso
 * {@code tenantId} es una columna normal y no un {@code @TenantId}. {@code state} y el vínculo con el navegador se guardan hasheados.
 */
@Entity
@Table(name = "sso_flow")
public class SsoFlow {
    @Id @Column(name = "state_hash") private String stateHash;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String provider;
    @Column(nullable = false) private String nonce;
    @Column(name = "code_verifier", nullable = false) private String codeVerifier;
    @Column(name = "return_host", nullable = false) private String returnHost;
    @Column(name = "next_path") private String nextPath;
    @Column(name = "binding_hash", nullable = false) private String bindingHash;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;

    protected SsoFlow() { }

    public SsoFlow(String stateHash, UUID tenantId, String provider, String nonce, String codeVerifier, String returnHost,
                   String nextPath, String bindingHash, Instant expiresAt) {
        this.stateHash = stateHash;
        this.tenantId = tenantId;
        this.provider = provider;
        this.nonce = nonce;
        this.codeVerifier = codeVerifier;
        this.returnHost = returnHost;
        this.nextPath = nextPath;
        this.bindingHash = bindingHash;
        this.expiresAt = expiresAt;
    }

    public String getStateHash() { return stateHash; }
    public UUID getTenantId() { return tenantId; }
    public String getProvider() { return provider; }
    public String getNonce() { return nonce; }
    public String getCodeVerifier() { return codeVerifier; }
    public String getReturnHost() { return returnHost; }
    public String getNextPath() { return nextPath; }
    public String getBindingHash() { return bindingHash; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public boolean isExpired(Instant now) { return !expiresAt.isAfter(now); }
}
