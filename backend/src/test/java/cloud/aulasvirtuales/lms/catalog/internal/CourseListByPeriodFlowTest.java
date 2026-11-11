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

/** El filtro por periodo de la lista de cursos. */
class CourseListByPeriodFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("clbp");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    private String course(String code) {
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(code, code));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Crea un periodo, le asigna un curso y lo deja en el estado pedido (se asigna antes de cerrar). */
    private String periodWithCourse(String name, String status, String courseId) {
        var r = api.post(admin, "/api/tenant/periods", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        String periodId = TenantApi.json(r, "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(periodId))).hasStatusOk();
        if (!"PLANNED".equals(status)) {
            assertThat(api.put(admin, "/api/tenant/periods/" + periodId + "/status", "{\"status\":\"%s\"}".formatted(status))).hasStatusOk();
        }
        return periodId;
    }

    private List<String> shortNames(String query) {
        var r = api.get(admin, "/api/tenant/courses" + query);
        assertThat(r).hasStatusOk();
        List<String> names = TenantApi.json(r, "$.content[*].shortName");
        return names;
    }

    private long total(String query) {
        return ((Number) TenantApi.json(api.get(admin, "/api/tenant/courses" + query), "$.totalElements")).longValue();
    }

    /** Cuatro cursos: sin periodo, ACTIVE, PLANNED y CLOSED. Devuelve el id del periodo cerrado. */
    private String fourCourses() {
        course("LP-NONE");
        periodWithCourse("Activo", "ACTIVE", course("LP-ACTIVE"));
        periodWithCourse("Planificado", "PLANNED", course("LP-PLANNED"));
        return periodWithCourse("Cerrado", "CLOSED", course("LP-CLOSED"));
    }

    @Test
    void withoutPeriodsTheDefaultListIsTheSameAsBefore() {
        course("LP-A");
        course("LP-B");
        course("LP-C");
        assertThat(shortNames("")).containsExactly("LP-A", "LP-B", "LP-C");
        assertThat(total("")).isEqualTo(total("?period=all")).isEqualTo(3);
        assertThat(shortNames("?period=current")).containsExactly("LP-A", "LP-B", "LP-C");
        assertThat(shortNames("?period=none")).containsExactly("LP-A", "LP-B", "LP-C");
    }

    @Test
    void theDefaultShowsActivePeriodsAndCoursesWithoutPeriod() {
        fourCourses();
        assertThat(shortNames("")).containsExactly("LP-ACTIVE", "LP-NONE");
        assertThat(shortNames("?period=current")).containsExactly("LP-ACTIVE", "LP-NONE");
        assertThat(total("")).isEqualTo(2);
    }

    @Test
    void allNoneAndAnIdFilterAsTheyRead() {
        String closed = fourCourses();
        assertThat(total("?period=all")).isEqualTo(4);
        assertThat(shortNames("?period=none")).containsExactly("LP-NONE");
        assertThat(shortNames("?period=" + closed)).containsExactly("LP-CLOSED");
    }

    @Test
    void theFilterCombinesWithSearchAndCategory() {
        String closed = fourCourses();
        assertThat(shortNames("?period=all&query=planif")).isEmpty();
        assertThat(shortNames("?period=all&query=lp-pl")).containsExactly("LP-PLANNED");
        assertThat(shortNames("?query=lp-")).containsExactly("LP-ACTIVE", "LP-NONE");
        assertThat(shortNames("?period=" + closed + "&query=lp-none")).isEmpty();

        var cat = api.post(admin, "/api/tenant/categories", "{\"name\":\"Cat LP\"}");
        assertThat(cat).hasStatus(201);
        String categoryId = TenantApi.json(cat, "$.id");
        var inCat = api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"LP-CAT\",\"fullName\":\"Curso cat\",\"categoryId\":\"%s\"}".formatted(categoryId));
        assertThat(inCat).hasStatus(201);
        assertThat(shortNames("?categoryId=" + categoryId)).containsExactly("LP-CAT");
        assertThat(shortNames("?period=none&categoryId=" + categoryId)).containsExactly("LP-CAT");
        assertThat(shortNames("?period=" + closed + "&categoryId=" + categoryId)).isEmpty();
    }

    @Test
    void anInvalidValueIs422() {
        assertThat(api.get(admin, "/api/tenant/courses?period=ayer")).hasStatus(422);
        assertThat(api.get(admin, "/api/tenant/courses?period=")).hasStatus(422);
    }
}
