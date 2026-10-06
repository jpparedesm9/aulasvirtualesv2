package cloud.aulasvirtuales.lms.tenancy.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "tenant_domain")
public class TenantDomain {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tenant_id")
    private Tenant tenant;

    @Column(nullable = false, unique = true)
    private String hostname;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DomainKind kind;

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false)
    private DomainVerificationStatus verificationStatus;

    @Column(name = "verification_token")
    private String verificationToken;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected TenantDomain() { }

    private TenantDomain(Tenant tenant, String hostname, DomainKind kind) {
        this.id = UUID.randomUUID();
        this.tenant = tenant;
        this.hostname = Objects.requireNonNull(hostname, "hostname").toLowerCase(Locale.ROOT);
        this.kind = kind;
    }

    public static TenantDomain subdomain(Tenant tenant, String hostname) {
        TenantDomain d = new TenantDomain(tenant, hostname, DomainKind.SUBDOMAIN);
        d.verificationStatus = DomainVerificationStatus.VERIFIED;
        d.verifiedAt = Instant.now();
        d.primary = true;
        return d;
    }

    public static TenantDomain custom(Tenant tenant, String hostname, String token) {
        TenantDomain d = new TenantDomain(tenant, hostname, DomainKind.CUSTOM);
        d.verificationStatus = DomainVerificationStatus.PENDING;
        d.verificationToken = token;
        return d;
    }

    public void markVerified() {
        this.verificationStatus = DomainVerificationStatus.VERIFIED;
        this.verifiedAt = Instant.now();
    }

    public void markFailed() { this.verificationStatus = DomainVerificationStatus.FAILED; }
    public void setPrimary(boolean primary) { this.primary = primary; }

    public UUID getId() { return id; }
    public Tenant getTenant() { return tenant; }
    public String getHostname() { return hostname; }
    public DomainKind getKind() { return kind; }
    public boolean isPrimary() { return primary; }
    public DomainVerificationStatus getVerificationStatus() { return verificationStatus; }
    public String getVerificationToken() { return verificationToken; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public boolean isVerified() { return verificationStatus == DomainVerificationStatus.VERIFIED; }
}
