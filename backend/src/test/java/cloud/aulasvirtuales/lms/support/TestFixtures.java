package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioning;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistration;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistrationResult;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class TestFixtures {

    public record ProvisionedTenant(UUID tenantId, String slug, String host, UUID adminUserId, String adminEmail, String adminPassword) { }

    private final TenantProvisioning provisioning;
    private final UserAccounts accounts;

    public TestFixtures(TenantProvisioning provisioning, UserAccounts accounts) {
        this.provisioning = provisioning;
        this.accounts = accounts;
    }

    public ProvisionedTenant provision(String prefix) {
        String slug = prefix + "-" + (System.nanoTime() % 1_000_000);
        String email = "admin@" + slug + ".test";
        String password = "AdminClave123";
        TenantRegistrationResult r = TenantContext.runAs(TenantContext.PLATFORM, () -> provisioning.register(
                new TenantRegistration("Instituto " + slug, slug, null, email, password, "Admin " + slug, "es")));
        UUID adminId = TenantContext.runAs(r.tenantId(), () -> accounts.findByLogin(email).orElseThrow().id());
        return new ProvisionedTenant(r.tenantId(), slug, slug + ".aulasvirtuales.cloud", adminId, email, password);
    }
}
