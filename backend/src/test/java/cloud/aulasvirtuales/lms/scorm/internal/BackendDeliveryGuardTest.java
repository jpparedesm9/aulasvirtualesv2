package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Class: BackendDeliveryGuardTest
 *
 * Outside dev and test, SCORM delivered by the backend needs a content host of its own: the package runs on that origin, so it must
 * never be the API's.
 */
class BackendDeliveryGuardTest {

    static final String API = "https://api.example.com";

    @Test
    void outsideDevAContentHostEqualToTheApiHostFailsStartup() {
        assertThatThrownBy(() -> BackendDeliveryGuard.check(true, false, "https://api.example.com/api/dev/scorm", API))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.scorm.content-base-url");
    }

    @Test
    void outsideDevAMissingContentBaseUrlFailsStartup() {
        assertThatThrownBy(() -> BackendDeliveryGuard.check(true, false, "", API))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.scorm.content-base-url");
    }

    @Test
    void outsideDevADistinctContentHostStarts() {
        assertThatCode(() -> BackendDeliveryGuard.check(true, false, "https://contenido.example.com/api/dev/scorm", API))
                .doesNotThrowAnyException();
    }

    @Test
    void devAndTestSkipTheCheck() {
        assertThatCode(() -> BackendDeliveryGuard.check(true, true, "https://api.example.com/api/dev/scorm", API))
                .doesNotThrowAnyException();
    }

    @Test
    void disabledDeliverySkipsTheCheck() {
        assertThatCode(() -> BackendDeliveryGuard.check(false, false, "https://api.example.com/api/dev/scorm", API))
                .doesNotThrowAnyException();
    }
}
