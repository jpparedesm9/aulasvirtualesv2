package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.stereotype.Component;

/**
 * Class: HibernateTenantResolver
 *
 * Indica a Hibernate la institución de cada sesión: la de {@code TenantContext}, o {@code PLATFORM} si no hay ninguna. Las entidades con
 * {@code @TenantId} se filtran y se rellenan con ese valor. Nadie se salta el filtro (no hay tenant "raíz"): para operar en otra
 * institución se usa {@code TenantContext.runAs}, y la sesión resuelve el tenant al abrir la transacción.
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
        return false;   // nadie salta el filtro @TenantId; el acceso cruzado se hace con TenantContext.runAs
    }
}
