package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.stereotype.Component;

/**
 * Class: HibernateTenantResolver
 *
 * Tells Hibernate the institution of each session: the one in {@code TenantContext}, or {@code PLATFORM} if there is none. Entities with
 * {@code @TenantId} are filtered and filled with that value. Nobody bypasses the filter (there is no "root" tenant): to operate on another
 * institution {@code TenantContext.runAs} is used, and the session resolves the tenant when the transaction opens.
 */
@Component
public class HibernateTenantResolver implements CurrentTenantIdentifierResolver<UUID> {

    @Override
    public UUID resolveCurrentTenantIdentifier() {
        return TenantContext.currentOrPlatform();
    }

    @Override
    public boolean validateExistingCurrentSessions() {
        return false;
    }

    @Override
    public boolean isRoot(UUID tenantId) {
        return false;   // nobody bypasses the @TenantId filter; cross access is done with TenantContext.runAs
    }
}
