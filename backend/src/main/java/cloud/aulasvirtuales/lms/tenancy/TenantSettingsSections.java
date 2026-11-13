package cloud.aulasvirtuales.lms.tenancy;

import java.util.Map;

/**
 * Escritura de una sola sección de los ajustes de la institución en contexto, sin tocar las demás (el {@code PUT /api/tenant/settings}
 * reemplaza el mapa completo). La sección se valida con las mismas reglas que ese endpoint; la caché del tenant se descarta al confirmar.
 */
public interface TenantSettingsSections {
    void put(String section, Map<String, Object> value);
}
