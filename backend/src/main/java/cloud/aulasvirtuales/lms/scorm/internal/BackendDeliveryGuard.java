package cloud.aulasvirtuales.lms.scorm.internal;

import java.net.URI;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Class: BackendDeliveryGuard
 *
 * Startup check for SCORM delivered by the backend ({@code app.scorm.backend-delivery=true}) outside the {@code dev} and {@code test}
 * profiles. The package's HTML runs on the origin of {@code app.scorm.content-base-url}, so that host must be on a registrable domain
 * other than the platform's (decision of the SCORM spec, 2026-11-14): under {@code app.tenancy.base-domain} a package could plant
 * cookies for every institution (session cookies carry no {@code __Host-} prefix) and its requests would be same-site. The host must
 * exist and must not be the API host, the base domain, a host under it, or a platform host. The application does not start otherwise.
 */
@Component
class BackendDeliveryGuard {

    BackendDeliveryGuard(Environment env, ScormProperties props,
                         @Value("${app.scorm.backend-delivery:false}") boolean backendDelivery,
                         @Value("${app.billing.public-api-base-url:}") String publicApiBaseUrl,
                         @Value("${app.tenancy.base-domain:}") String baseDomain,
                         @Value("${app.tenancy.platform-hosts:}") String platformHosts) {
        check(backendDelivery, env.matchesProfiles("dev", "test"), props.contentBaseUrl(), publicApiBaseUrl, baseDomain, platformHosts);
    }

    /**
     * Function: check
     *
     * Parameters:
     *    backendDelivery - whether the backend delivers SCORM content.
     *    devOrTest - whether the {@code dev} or {@code test} profile is active (they share one host on purpose).
     *    contentBaseUrl - {@code app.scorm.content-base-url}.
     *    publicApiBaseUrl - {@code app.billing.public-api-base-url}.
     *    baseDomain - {@code app.tenancy.base-domain}.
     *    platformHosts - {@code app.tenancy.platform-hosts}, comma separated.
     *
     * Throws:
     *    IllegalStateException - when delivery is on outside dev and test and the content host is missing, is the API host, is the
     *    base domain or under it, or is a platform host.
     */
    static void check(boolean backendDelivery, boolean devOrTest, String contentBaseUrl, String publicApiBaseUrl, String baseDomain,
                      String platformHosts) {
        if (!backendDelivery || devOrTest) return;
        String content = host(contentBaseUrl);
        if (content == null) {
            throw new IllegalStateException("app.scorm.backend-delivery=true needs app.scorm.content-base-url with a host of its own "
                    + "on another registrable domain (for example https://contenido.<other-domain>/api/dev/scorm)");
        }
        content = content.toLowerCase(Locale.ROOT);
        String api = host(publicApiBaseUrl);
        if (api != null && content.equals(api.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("app.scorm.content-base-url must not use the host of app.billing.public-api-base-url ("
                    + content + "): SCORM packages need a content host of their own");
        }
        String base = baseDomain == null ? "" : baseDomain.trim().toLowerCase(Locale.ROOT);
        if (!base.isEmpty() && (content.equals(base) || content.endsWith("." + base))) {
            throw new IllegalStateException("app.scorm.content-base-url (" + content + ") must not be app.tenancy.base-domain or a host "
                    + "under it: a package there could plant cookies for every institution; use another registrable domain");
        }
        if (platformHosts != null) {
            for (String platform : platformHosts.split(",")) {
                if (content.equals(platform.trim().toLowerCase(Locale.ROOT))) {
                    throw new IllegalStateException("app.scorm.content-base-url (" + content + ") must not be one of "
                            + "app.tenancy.platform-hosts");
                }
            }
        }
    }

    private static String host(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            String host = URI.create(url.trim()).getHost();
            return host == null || host.isBlank() ? null : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
