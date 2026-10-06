package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class IdentityTenantInitializer implements TenantInitializer {

    private final UserAccounts accounts;
    private final PasswordPolicy passwordPolicy;

    public IdentityTenantInitializer(UserAccounts accounts, PasswordPolicy passwordPolicy) {
        this.accounts = accounts;
        this.passwordPolicy = passwordPolicy;
    }

    @Override
    public int getOrder() { return 10; }

    @Override
    public void validate(TenantProvisioningContext ctx) {
        passwordPolicy.validate(ctx.adminPassword(), PasswordPolicy.PolicyRules.DEFAULT);
    }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        String local = ctx.adminEmail().substring(0, ctx.adminEmail().indexOf('@')).toLowerCase().replaceAll("[^a-z0-9._-]", "");
        String username = local.isBlank() ? "admin" : local;
        var admin = TenantContext.runAs(ctx.tenantId(), () -> accounts.create(
                new NewUser(username, ctx.adminEmail(), ctx.adminDisplayName(), ctx.adminPassword(), ctx.defaultLocale())));
        ctx.adminUserId(admin.id());
    }
}
