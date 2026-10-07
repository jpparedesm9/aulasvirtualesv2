package cloud.aulasvirtuales.lms.theming.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tenant_theme")
public class TenantTheme {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "theme_code", nullable = false) private String themeCode;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> overrides = new HashMap<>();
    @Column(name = "logo_asset_id") private UUID logoAssetId;
    @Column(name = "favicon_asset_id") private UUID faviconAssetId;
    @Column(name = "custom_css", nullable = false) private String customCss = "";
    @Column(nullable = false) private long version = 1;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected TenantTheme() { }

    public TenantTheme(String themeCode) {
        this.id = UUID.randomUUID();
        this.themeCode = themeCode;
    }

    public String getThemeCode() { return themeCode; }
    public Map<String, Object> getOverrides() { return overrides; }
    public UUID getLogoAssetId() { return logoAssetId; }
    public UUID getFaviconAssetId() { return faviconAssetId; }
    public String getCustomCss() { return customCss; }
    public long getVersion() { return version; }

    public void update(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss) {
        this.themeCode = themeCode;
        this.overrides = overrides == null ? new HashMap<>() : new HashMap<>(overrides);
        this.logoAssetId = logoAssetId;
        this.faviconAssetId = faviconAssetId;
        this.customCss = customCss == null ? "" : customCss;
        this.version++;
        this.updatedAt = Instant.now();
    }
}
