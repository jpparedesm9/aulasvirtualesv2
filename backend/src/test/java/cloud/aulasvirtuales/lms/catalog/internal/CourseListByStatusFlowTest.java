package cloud.aulasvirtuales.lms.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Class: CourseListByStatusFlowTest
 *
 * The {@code status} filter (visible, hidden, readonly) of the course list.
 */
class CourseListByStatusFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("clbs");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    private String course(String code, boolean visible) {
        var r = api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\",\"visible\":%s}".formatted(code, code, visible));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Creates a period, assigns the course to it and closes it (assigned before closing, as the period rules require). */
    private void closedPeriodWith(String courseId) {
        var r = api.post(admin, "/api/tenant/periods", "{\"name\":\"Cerrado\"}");
        assertThat(r).hasStatus(201);
        String periodId = TenantApi.json(r, "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(periodId))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + periodId + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    private List<String> shortNames(String token, String query) {
        var r = api.get(token, "/api/tenant/courses" + query);
        assertThat(r).hasStatusOk();
        List<String> names = TenantApi.json(r, "$.content[*].shortName");
        return names;
    }

    /** Three courses: visible, hidden, and visible inside a closed period. */
    private void threeCourses() {
        course("ST-VISIBLE", true);
        course("ST-HIDDEN", false);
        closedPeriodWith(course("ST-CLOSED", true));
    }

    @Test
    void eachStatusKeepsOnlyItsCourses() {
        threeCourses();
        String base = "?includeHidden=true&period=all";
        assertThat(shortNames(admin, base)).containsExactlyInAnyOrder("ST-VISIBLE", "ST-HIDDEN", "ST-CLOSED");
        assertThat(shortNames(admin, base + "&status=all")).containsExactlyInAnyOrder("ST-VISIBLE", "ST-HIDDEN", "ST-CLOSED");
        assertThat(shortNames(admin, base + "&status=hidden")).containsExactly("ST-HIDDEN");
        assertThat(shortNames(admin, base + "&status=visible")).containsExactlyInAnyOrder("ST-VISIBLE", "ST-CLOSED");
        assertThat(shortNames(admin, base + "&status=readonly")).containsExactly("ST-CLOSED");
    }

    @Test
    void anUnknownStatusIsRejected() {
        assertThat(api.get(admin, "/api/tenant/courses?status=xyz")).hasStatus(422);
    }

    @Test
    void anOrdinaryUserCannotSeeHiddenCoursesThroughTheFilter() {
        threeCourses();
        api.createUser(admin, "alumno");
        String alumno = api.login("alumno", "ClaveUser123");
        var r = api.get(alumno, "/api/tenant/courses?status=hidden&includeHidden=true&period=all");
        assertThat(r).hasStatusOk();
        assertThat(((Number) TenantApi.json(r, "$.totalElements")).longValue()).isZero();
    }
}
