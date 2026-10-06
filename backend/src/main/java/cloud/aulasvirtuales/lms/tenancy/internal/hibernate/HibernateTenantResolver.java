package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.stereotype.Component;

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
        return false;   // nadie salta el filtro @TenantId; el acceso cruzado se hace con TenantContext.runAs
    }
}
