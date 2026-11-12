package cloud.aulasvirtuales.lms.identity.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "app_user")
public class AppUser {

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String username;
    @Column(nullable = false) private String email;
    @Column(name = "password_hash") private String passwordHash;
    @Column(name = "auth_method", nullable = false) private String authMethod = "LOCAL";
    @Enumerated(EnumType.STRING) @Column(nullable = false) private UserStatus status = UserStatus.ACTIVE;
    @Column(name = "display_name", nullable = false) private String displayName;
    @Column(nullable = false) private String locale = "es";
    @Column(nullable = false) private String timezone = "UTC";
    @Column(name = "national_id") private String nationalId;
    @Column(name = "failed_login_count", nullable = false) private int failedLoginCount;
    @Column(name = "last_failed_login_at") private Instant lastFailedLoginAt;
    @Column(name = "locked_until") private Instant lockedUntil;
    @Column(name = "last_login_at") private Instant lastLoginAt;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected AppUser() { }

    public AppUser(String username, String email, String displayName, String locale) {
        this.id = UUID.randomUUID();
        this.username = username;
        this.email = email;
        this.displayName = displayName;
        if (locale != null) this.locale = locale;
    }

    @PreUpdate void touch() { updatedAt = Instant.now(); }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getAuthMethod() { return authMethod; }
    public UserStatus getStatus() { return status; }
    public String getDisplayName() { return displayName; }
    public String getLocale() { return locale; }
    public String getTimezone() { return timezone; }
    public String getNationalId() { return nationalId; }
    public int getFailedLoginCount() { return failedLoginCount; }
    public Instant getLastFailedLoginAt() { return lastFailedLoginAt; }
    public Instant getLockedUntil() { return lockedUntil; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public Instant getCreatedAt() { return createdAt; }

    public void setPasswordHash(String hash) { this.passwordHash = hash; }
    public void setStatus(UserStatus status) { this.status = status; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public void setLocale(String locale) { this.locale = locale; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public void setEmail(String email) { this.email = email; }
    public void setNationalId(String nationalId) { this.nationalId = nationalId; }

    public boolean isLocked(Instant now) { return lockedUntil != null && lockedUntil.isAfter(now); }

    public void recordFailedLogin(Instant now, int threshold, java.time.Duration window, java.time.Duration lockDuration) {
        if (lastFailedLoginAt == null || lastFailedLoginAt.plus(window).isBefore(now)) failedLoginCount = 0;
        failedLoginCount++;
        lastFailedLoginAt = now;
        if (threshold > 0 && failedLoginCount >= threshold) lockedUntil = now.plus(lockDuration);
    }

    /** Ingreso por un proveedor externo: anota la fecha sin tocar el contador ni el bloqueo de la contraseña. */
    public void touchLastLogin(Instant now) { this.lastLoginAt = now; }

    public void recordSuccessfulLogin(Instant now) {
        failedLoginCount = 0;
        lastFailedLoginAt = null;
        lockedUntil = null;
        lastLoginAt = now;
    }
}
