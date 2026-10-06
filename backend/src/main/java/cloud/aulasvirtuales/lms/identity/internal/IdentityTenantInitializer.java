package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class IdentityTenantInitializer implements TenantInitializer {

    private final UserAccounts accounts;

    public IdentityTenantInitializer(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public int getOrder() { return 10; }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        String local = ctx.adminEmail().substring(0, ctx.adminEmail().indexOf('@')).toLowerCase().replaceAll("[^a-z0-9._-]", "");
        String username = local.isBlank() ? "admin" : local;
        var admin = TenantContext.runAs(ctx.tenantId(), () -> accounts.create(
                new NewUser(username, ctx.adminEmail(), ctx.adminDisplayName(), ctx.adminPassword(), ctx.defaultLocale())));
        ctx.adminUserId(admin.id());
    }
}
