package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.tenancy")
public record TenancyProperties(String baseDomain, List<String> platformHosts, List<String> reservedSlugs) {
    public boolean isPlatformHost(String host) {
        return platformHosts.contains(host);
    }
}
