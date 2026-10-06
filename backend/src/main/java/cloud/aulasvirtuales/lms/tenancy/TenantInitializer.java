package cloud.aulasvirtuales.lms.tenancy;

import org.springframework.core.Ordered;

public interface TenantInitializer extends Ordered {
    /** Validación previa sin efectos: se ejecuta antes de escribir nada. {@code ctx.tenantId()} aún es nulo. */
    default void validate(TenantProvisioningContext ctx) { }

    void initialize(TenantProvisioningContext ctx);
}
