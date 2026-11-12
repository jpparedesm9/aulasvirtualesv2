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
    /**
     * Como {@link #resolveHost} pero acepta también las instituciones {@code SUSPENDED} (nunca las {@code PENDING}): solo para la
     * verificación pública de certificados (spec frente C §10), que sigue funcionando con la institución suspendida. Caché propia.
     */
    Optional<UUID> resolveHostForVerification(String normalizedHost);
    /** Ids de las instituciones activas (para tareas programadas que recorren todos los tenants). */
    List<UUID> activeTenantIds();
    /**
     * Hostnames de los dominios propios ({@code CUSTOM}) {@code VERIFIED} de las instituciones activas, de todas (lectura global: la tabla
     * de dominios no tiene RLS), ordenados y sin duplicados. Los subdominios de la plataforma no entran: ya los cubre {@code *.<base>}.
     */
    List<String> verifiedCustomHostnames();
    /** Descarta la información cacheada del tenant (tras modificar sus ajustes por fuera de la administración habitual). */
    void evict(UUID tenantId);
    boolean isPlatformHost(String normalizedHost);
}
