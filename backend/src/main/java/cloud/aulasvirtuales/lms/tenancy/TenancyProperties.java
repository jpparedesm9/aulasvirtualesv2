package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Class: TenancyProperties
 *
 * {@code app.tenancy.*} configuration.
 *
 * Parameters:
 *
 *    baseDomain    - Base domain under which the institutions' subdomains live.
 *    platformHosts - Hosts that belong to the platform, not to an institution.
 *    reservedSlugs - Identifiers that no institution can use.
 */
@ConfigurationProperties("app.tenancy")
public record TenancyProperties(String baseDomain, List<String> platformHosts, List<String> reservedSlugs) {
    public boolean isPlatformHost(String host) {
        return platformHosts.contains(host);
    }
}
