package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class AccessTenantInitializer implements TenantInitializer {
    private final Permissions permissions;

    public AccessTenantInitializer(Permissions permissions) {
        this.permissions = permissions;
    }

    @Override public int getOrder() { return 20; }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        permissions.initializeTenant(ctx.tenantId(), ctx.adminUserId());
    }
}
