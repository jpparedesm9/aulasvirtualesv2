package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

/**
 * Class: TenantProvisioningContext
 *
 * Data of the institution being created, shared by the {@link TenantInitializer} instances during registration. {@code tenantId} is
 * null in the prior validation phase (nothing has been written yet). {@code adminUserId} is set by the identity module when creating the
 * administrator, and read by the later initializers (e.g. access's, which assigns them the admin role).
 * {@code adminPassword} travels in the clear only during provisioning.
 */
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
    /**
     * Function: adminUserId
     *
     * Returns:
     *
     *    The administrator created by the identity initializer, or null if it does not exist yet.
     */
    public UUID adminUserId() { return adminUserId; }

    /**
     * Function: adminUserId
     *
     * Parameters:
     *
     *    id - Newly created administrator.
     */
    public void adminUserId(UUID id) { this.adminUserId = id; }
}
