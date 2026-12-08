package cloud.aulasvirtuales.lms.scorm.internal;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Class: BackendDeliveryGuard
 *
 * Startup check for SCORM delivered by the backend ({@code app.scorm.backend-delivery=true}) outside the {@code dev} and {@code test}
 * profiles: the package's HTML runs on the origin of {@code app.scorm.content-base-url}, so that host must exist and must not be the
 * API host ({@code app.billing.public-api-base-url}), or a package could act with the API's origin. The application does not start
 * otherwise.
 */
@Component
class BackendDeliveryGuard {

    BackendDeliveryGuard(Environment env, ScormProperties props,
                         @Value("${app.scorm.backend-delivery:false}") boolean backendDelivery,
                         @Value("${app.billing.public-api-base-url:}") String publicApiBaseUrl) {
        check(backendDelivery, env.matchesProfiles("dev", "test"), props.contentBaseUrl(), publicApiBaseUrl);
    }

    /**
     * Function: check
     *
     * Parameters:
     *    backendDelivery - whether the backend delivers SCORM content.
     *    devOrTest - whether the {@code dev} or {@code test} profile is active (they share one host on purpose).
     *    contentBaseUrl - {@code app.scorm.content-base-url}.
     *    publicApiBaseUrl - {@code app.billing.public-api-base-url}.
     *
     * Throws:
     *    IllegalStateException - when delivery is on outside dev and test and the content host is missing or is the API host.
     */
    static void check(boolean backendDelivery, boolean devOrTest, String contentBaseUrl, String publicApiBaseUrl) {
        if (!backendDelivery || devOrTest) return;
        String content = host(contentBaseUrl);
        if (content == null) {
            throw new IllegalStateException("app.scorm.backend-delivery=true needs app.scorm.content-base-url with a host of its own "
                    + "(for example https://contenido.<domain>/api/dev/scorm)");
        }
        if (content.equalsIgnoreCase(host(publicApiBaseUrl))) {
            throw new IllegalStateException("app.scorm.content-base-url must not use the host of app.billing.public-api-base-url ("
                    + content + "): SCORM packages need a content host of their own");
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
