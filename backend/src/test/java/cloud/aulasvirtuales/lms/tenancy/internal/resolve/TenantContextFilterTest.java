package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * Class: TenantContextFilterTest
 *
 * Public files and backend-delivered SCORM are requested by the browser on hosts that are neither a platform host nor an institution's
 * (the API host, the content host): the key or the signed token carries the institution, so the filter lets them through. A tricked
 * path never does.
 */
class TenantContextFilterTest {

    private final TenantContextFilter filter = new TenantContextFilter(null, null, null);

    private boolean skipped(String rawUri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", rawUri);
        return filter.shouldNotFilter(request);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/public/files/t/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002",
            "/api/dev/scorm/player/tok",
            "/api/dev/scorm/p/tok/m1/index.html",
            "/api/dev/scorm/p/tok/a%20b.html",
            "/api/dev/scorm/p/tok/mo%CC%81dulo/cafe%CC%81.html" })
    void tenantlessRoutesSkipTheFilter(String uri) {
        assertThat(skipped(uri)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/public/files/../tenant/courses",
            "/api/public/files/%2e%2e/tenant/courses",
            "/api/public/files//t/x",
            "/api/public/files/x;y",
            "/api/dev/scorm/p/tok/../../../api/tenant/courses",
            "/api/dev/scorm/p/tok/%2e%2e/%2E%2E/api/tenant/courses",
            "/api/dev/scorm/p/tok/a%2fb",
            "/api/dev/scorm/p/tok/a%5Cb",
            "/api/dev/scorm/p/tok/x;jsessionid=1",
            "/api/dev/scorm/p/tok//x",
            "/api/dev/scorm/p/tok/./x",
            "/api/public/filesX/t/x",
            "/api/dev/scormX/p/tok/x",
            "/api/public/site/home",
            "/api/tenant/courses" })
    void anythingElseIsFiltered(String uri) {
        assertThat(skipped(uri)).isFalse();
    }
}
