package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Class: BackendDeliveryGuardTest
 *
 * Outside dev and test, SCORM delivered by the backend needs a content host on another registrable domain: the package runs on that
 * origin, and on a subdomain of the platform's domain it could plant cookies for every institution (session cookies carry no
 * {@code __Host-} prefix). So it must never be the API host, the base domain, a host under it, or a platform host.
 */
class BackendDeliveryGuardTest {

    static final String API = "https://api.example.com";
    static final String BASE_DOMAIN = "example.com";
    static final String PLATFORM_HOSTS = "example.com,www.example.com";

    private static void check(boolean delivery, boolean devOrTest, String content) {
        BackendDeliveryGuard.check(delivery, devOrTest, content, API, BASE_DOMAIN, PLATFORM_HOSTS);
    }

    @Test
    void outsideDevAContentHostEqualToTheApiHostFailsStartup() {
        assertThatThrownBy(() -> check(true, false, "https://api.example.com/api/dev/scorm"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.scorm.content-base-url");
    }

    @Test
    void outsideDevAMissingContentBaseUrlFailsStartup() {
        assertThatThrownBy(() -> check(true, false, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.scorm.content-base-url");
    }

    @Test
    void outsideDevAContentHostUnderTheBaseDomainFailsStartup() {
        assertThatThrownBy(() -> check(true, false, "https://Contenido.Example.com/api/dev/scorm"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.tenancy.base-domain");
    }

    @Test
    void outsideDevTheBaseDomainItselfFailsStartup() {
        assertThatThrownBy(() -> check(true, false, "https://example.com/api/dev/scorm"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.tenancy.base-domain");
    }

    @Test
    void outsideDevAPlatformHostFailsStartup() {
        assertThatThrownBy(() -> BackendDeliveryGuard.check(true, false, "https://portal.other.org/api/dev/scorm", API, BASE_DOMAIN,
                "example.com, portal.other.org"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.tenancy.platform-hosts");
    }

    @Test
    void outsideDevAHostOnAnotherRegistrableDomainStarts() {
        assertThatCode(() -> check(true, false, "https://contenido.example-content.org/api/dev/scorm")).doesNotThrowAnyException();
        // A look-alike suffix is not "under" the base domain.
        assertThatCode(() -> check(true, false, "https://notexample.com/api/dev/scorm")).doesNotThrowAnyException();
    }

    @Test
    void devAndTestSkipTheCheck() {
        assertThatCode(() -> check(true, true, "https://api.example.com/api/dev/scorm")).doesNotThrowAnyException();
    }

    @Test
    void disabledDeliverySkipsTheCheck() {
        assertThatCode(() -> check(false, false, "https://api.example.com/api/dev/scorm")).doesNotThrowAnyException();
    }
}
