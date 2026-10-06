package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;

/** Corre después de identity (10) y access (20): permite probar el rollback con datos ya confirmados en el tenant. */
@Component
public class FailingTenantInitializer implements TenantInitializer {

    public static final AtomicBoolean FAIL = new AtomicBoolean(false);

    @Override
    public int getOrder() { return 25; }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        if (FAIL.get()) throw new IllegalStateException("boom");
    }
}
