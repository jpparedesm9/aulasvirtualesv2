package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

public class TenantProvisioningContext {
    private final UUID tenantId;
    private final String slug;
    private final String name;
    private final String defaultLocale;
    private final String adminEmail;
    private final String adminPassword;
    private final String adminDisplayName;
    private final String primaryHostname;
    private UUID adminUserId;

    public TenantProvisioningContext(UUID tenantId, String slug, String name, String defaultLocale, String adminEmail,
                                     String adminPassword, String adminDisplayName, String primaryHostname) {
        this.tenantId = tenantId; this.slug = slug; this.name = name; this.defaultLocale = defaultLocale;
        this.adminEmail = adminEmail; this.adminPassword = adminPassword; this.adminDisplayName = adminDisplayName;
        this.primaryHostname = primaryHostname;
    }

    public UUID tenantId() { return tenantId; }
    public String slug() { return slug; }
    public String name() { return name; }
    public String defaultLocale() { return defaultLocale; }
    public String adminEmail() { return adminEmail; }
    public String adminPassword() { return adminPassword; }
    public String adminDisplayName() { return adminDisplayName; }
    public String primaryHostname() { return primaryHostname; }
    public UUID adminUserId() { return adminUserId; }
    public void adminUserId(UUID id) { this.adminUserId = id; }
}
