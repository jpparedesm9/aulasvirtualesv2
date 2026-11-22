package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Class: TenancyProperties
 *
 * Configuración {@code app.tenancy.*}.
 *
 * Parameters:
 *
 *    baseDomain    - Dominio base bajo el que viven los subdominios de las instituciones.
 *    platformHosts - Hosts que corresponden a la plataforma, no a una institución.
 *    reservedSlugs - Identificadores que ninguna institución puede usar.
 */
@ConfigurationProperties("app.tenancy")
public record TenancyProperties(String baseDomain, List<String> platformHosts, List<String> reservedSlugs) {
    public boolean isPlatformHost(String host) {
        return platformHosts.contains(host);
    }
}
