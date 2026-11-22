package cloud.aulasvirtuales.lms.tenancy;

import java.util.Map;

/**
 * Interface: TenantSettingsSections
 *
 * Escritura de una sola sección de los ajustes de la institución en contexto, sin tocar las demás (el {@code PUT /api/tenant/settings}
 * reemplaza el mapa completo). La sección se valida con las mismas reglas que ese endpoint; la caché del tenant se descarta al confirmar.
 */
public interface TenantSettingsSections {
    /**
     * Function: put
     *
     * Parameters:
     *
     *    section - Nombre de la sección (p. ej. {@code grading}).
     *    value   - Contenido completo de la sección; reemplaza al anterior.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si la sección o su forma no son válidas.
     */
    void put(String section, Map<String, Object> value);
}
