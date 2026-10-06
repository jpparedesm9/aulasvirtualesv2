package cloud.aulasvirtuales.lms.tenancy;

import java.util.Optional;
import java.util.UUID;

public interface TenantLookup {
    Optional<TenantInfo> current();
    TenantInfo require();
    Optional<TenantInfo> byId(UUID tenantId);
    /** Devuelve el tenant cuyo dominio VERIFIED coincide con el host normalizado; vacío si es host de plataforma o desconocido. */
    Optional<UUID> resolveHost(String normalizedHost);
    boolean isPlatformHost(String normalizedHost);
}
