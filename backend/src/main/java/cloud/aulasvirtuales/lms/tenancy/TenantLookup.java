package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TenantLookup {
    Optional<TenantInfo> current();
    TenantInfo require();
    Optional<TenantInfo> byId(UUID tenantId);
    /** Devuelve el tenant cuyo dominio VERIFIED coincide con el host normalizado; vacío si es host de plataforma o desconocido. */
    Optional<UUID> resolveHost(String normalizedHost);
    /** Ids de las instituciones activas (para tareas programadas que recorren todos los tenants). */
    List<UUID> activeTenantIds();
    /** Descarta la información cacheada del tenant (tras modificar sus ajustes por fuera de la administración habitual). */
    void evict(UUID tenantId);
    boolean isPlatformHost(String normalizedHost);
}
