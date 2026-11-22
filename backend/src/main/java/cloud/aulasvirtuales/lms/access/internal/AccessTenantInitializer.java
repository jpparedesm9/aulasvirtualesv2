package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

/**
 * Class: AccessTenantInitializer
 *
 * Step of the provisioning of a new institution that creates its context tree, the default roles and the first user's admin role
 * (see {@code Permissions.initializeTenant}). Order 20.
 */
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
