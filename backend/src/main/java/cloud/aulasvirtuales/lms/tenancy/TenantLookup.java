package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: TenantLookup
 *
 * API pública de consulta de instituciones y de resolución de hosts. Las respuestas se cachean 60 segundos (también las negativas); tras
 * modificar una institución se debe llamar a {@link #evict(UUID)}. Solo resuelven las instituciones ACTIVE (las PENDING y SUSPENDED se
 * tratan como inexistentes), salvo {@link #resolveHostForVerification(String)}.
 */
public interface TenantLookup {

    /**
     * Function: current
     *
     * Returns:
     *
     *    La institución del {@code TenantContext} actual; vacío si el contexto es de plataforma o no hay ninguno.
     */
    Optional<TenantInfo> current();

    /**
     * Function: require
     *
     * Returns:
     *
     *    La institución del contexto actual.
     *
     * Throws:
     *
     *    DomainException con {@code TENANT_REQUIRED} si no hay institución en el contexto.
     */
    TenantInfo require();

    /**
     * Function: byId
     *
     * Parameters:
     *
     *    tenantId - Institución.
     *
     * Returns:
     *
     *    Su información (en cualquier estado), o vacío si no existe.
     */
    Optional<TenantInfo> byId(UUID tenantId);

    /**
     * Function: resolveHost
     *
     * Devuelve el tenant cuyo dominio VERIFIED coincide con el host normalizado; vacío si es host de plataforma o desconocido.
     *
     * Parameters:
     *
     *    normalizedHost - Host en minúsculas y sin puerto.
     *
     * Returns:
     *
     *    La institución ACTIVE dueña del host, o vacío.
     */
    Optional<UUID> resolveHost(String normalizedHost);
    /**
     * Function: resolveHostForVerification
     *
     * Como {@link #resolveHost} pero acepta también las instituciones {@code SUSPENDED} (nunca las {@code PENDING}): solo para la
     * verificación pública de certificados (spec frente C §10), que sigue funcionando con la institución suspendida. Caché propia.
     *
     * Parameters:
     *
     *    normalizedHost - Host en minúsculas y sin puerto.
     *
     * Returns:
     *
     *    La institución ACTIVE o SUSPENDED dueña del host, o vacío.
     */
    Optional<UUID> resolveHostForVerification(String normalizedHost);
    /**
     * Function: activeTenantIds
     *
     * Returns:
     *
     *    Ids de las instituciones activas (para tareas programadas que recorren todos los tenants).
     */
    List<UUID> activeTenantIds();
    /**
     * Function: verifiedCustomHostnames
     *
     * Hostnames de los dominios propios ({@code CUSTOM}) {@code VERIFIED} de las instituciones activas, de todas (lectura global: la tabla
     * de dominios no tiene RLS), ordenados y sin duplicados. Los subdominios de la plataforma no entran: ya los cubre el comodín del dominio base.
     */
    List<String> verifiedCustomHostnames();
    /**
     * Function: evict
     *
     * Descarta la información cacheada del tenant (tras modificar sus ajustes por fuera de la administración habitual).
     *
     * Parameters:
     *
     *    tenantId - Institución modificada.
     */
    void evict(UUID tenantId);
    /**
     * Function: isPlatformHost
     *
     * Parameters:
     *
     *    normalizedHost - Host en minúsculas y sin puerto.
     *
     * Returns:
     *
     *    true si es uno de los hosts de plataforma configurados ({@code app.tenancy.platform-hosts}), no de una institución.
     */
    boolean isPlatformHost(String normalizedHost);
}
