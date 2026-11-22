package cloud.aulasvirtuales.lms.tenancy;

import org.springframework.core.Ordered;

/**
 * Interface: TenantInitializer
 *
 * Extension point of institution registration: each module that needs initial data per institution (administrator, roles,
 * settings...) registers a bean. They run in the order of {@link Ordered#getOrder()} and each opens its own transaction inside
 * the institution's context. If one fails, {@code TenantProvisioningService} deletes the whole institution (the cascading delete
 * cleans up what was already written). That is why order matters: identity's goes before access's, which needs the administrator.
 */
public interface TenantInitializer extends Ordered {

    /**
     * Function: validate
     *
     * Prior validation with no effects: it runs before anything is written. {@code ctx.tenantId()} is still null.
     *
     * Parameters:
     *
     *    ctx - Registration data.
     *
     * Throws:
     *
     *    DomainException if the data is not acceptable.
     */
    default void validate(TenantProvisioningContext ctx) { }

    /**
     * Function: initialize
     *
     * Writes the module's initial data for the new institution (it already exists in PENDING state).
     *
     * Parameters:
     *
     *    ctx - Registration data, with the institution id.
     */
    void initialize(TenantProvisioningContext ctx);
}
