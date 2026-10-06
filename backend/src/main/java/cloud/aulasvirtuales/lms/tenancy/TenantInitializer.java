package cloud.aulasvirtuales.lms.tenancy;

import org.springframework.core.Ordered;

public interface TenantInitializer extends Ordered {
    void initialize(TenantProvisioningContext ctx);
}
