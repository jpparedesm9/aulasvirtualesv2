package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Class: TenantInfo
 *
 * Vista inmutable de una institución.
 *
 * Parameters:
 *
 *    id                - Identificador.
 *    slug              - Identificador del subdominio.
 *    name              - Nombre visible.
 *    status            - Estado: PENDING, ACTIVE o SUSPENDED.
 *    defaultLocale     - Idioma por defecto.
 *    supportedLocales  - Idiomas admitidos.
 *    settings          - Ajustes por secciones (política de contraseñas, bloqueo, calificaciones...).
 *    primaryHostname   - Host principal; si no hay dominio primario marcado, el subdominio del slug bajo el dominio base.
 */
public record TenantInfo(UUID id, String slug, String name, TenantStatus status, String defaultLocale,
                         List<String> supportedLocales, Map<String, Object> settings, String primaryHostname) {
}
