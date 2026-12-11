package cloud.aulasvirtuales.lms.auth.internal.sso.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Class: SsoFlow
 *
 * Sign-in flow in progress. Global table without RLS (the central return has no institution in context), which is why
 * {@code tenantId} is a plain column and not a {@code @TenantId}. The {@code state} and the browser binding are stored hashed.
 * {@code client} says who started it, {@code web} or {@code app} (the mobile app), and decides where the central return goes.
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
    @Column(nullable = false) private String client;

    protected SsoFlow() { }

    public SsoFlow(String stateHash, UUID tenantId, String provider, String nonce, String codeVerifier, String returnHost,
                   String nextPath, String bindingHash, Instant expiresAt, String client) {
        this.stateHash = stateHash;
        this.tenantId = tenantId;
        this.provider = provider;
        this.nonce = nonce;
        this.codeVerifier = codeVerifier;
        this.returnHost = returnHost;
        this.nextPath = nextPath;
        this.bindingHash = bindingHash;
        this.expiresAt = expiresAt;
        this.client = client;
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
    public String getClient() { return client; }
    public boolean isExpired(Instant now) { return !expiresAt.isAfter(now); }
}
