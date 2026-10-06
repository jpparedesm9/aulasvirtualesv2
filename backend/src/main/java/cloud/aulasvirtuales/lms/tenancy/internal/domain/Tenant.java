package cloud.aulasvirtuales.lms.tenancy.internal.domain;

import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tenant")
public class Tenant {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TenantStatus status;

    @Column(name = "default_locale", nullable = false)
    private String defaultLocale;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "supported_locales", nullable = false, columnDefinition = "text[]")
    private List<String> supportedLocales = new ArrayList<>(List.of("es", "en"));

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> settings = new HashMap<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected Tenant() { }

    public Tenant(String slug, String name, String defaultLocale) {
        this.id = UUID.randomUUID();
        this.slug = slug;
        this.name = name;
        this.defaultLocale = defaultLocale;
        this.status = TenantStatus.ACTIVE;
        if (!supportedLocales.contains(defaultLocale)) supportedLocales.add(0, defaultLocale);
    }

    @PreUpdate
    void touch() { updatedAt = Instant.now(); }

    public UUID getId() { return id; }
    public String getSlug() { return slug; }
    public String getName() { return name; }
    public TenantStatus getStatus() { return status; }
    public String getDefaultLocale() { return defaultLocale; }
    public List<String> getSupportedLocales() { return supportedLocales; }
    public Map<String, Object> getSettings() { return settings; }
    public Instant getCreatedAt() { return createdAt; }

    public void rename(String name) { this.name = name; }
    public void setStatus(TenantStatus status) { this.status = status; }
    public void setDefaultLocale(String locale) { this.defaultLocale = locale; }
    public void setSupportedLocales(List<String> locales) { this.supportedLocales = new ArrayList<>(locales); }
    public void setSettings(Map<String, Object> settings) { this.settings = new HashMap<>(settings); }
}
