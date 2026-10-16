package cloud.aulasvirtuales.lms.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class CatalogFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Courses courses;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("cat");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    private String category(String name, String parentId) {
        String body = parentId == null ? "{\"name\":\"%s\"}".formatted(name) : "{\"name\":\"%s\",\"parentId\":\"%s\"}".formatted(name, parentId);
        return TenantApi.json(api.post(admin, "/api/tenant/categories", body), "$.id");
    }

    private String course(String code, String categoryId) {
        String cat = categoryId == null ? "" : ",\"categoryId\":\"" + categoryId + "\"";
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"%s}".formatted(code, code, cat));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    @Test
    void adminBuildsTreeAndCoursesAreListedBySubtree() {
        String ciencias = category("Ciencias", null);
        String fisica = category("Física", ciencias);
        String letras = category("Letras", null);
        course("FIS101", fisica);
        course("LIT101", letras);
        course("SUELTO", null);

        assertThat(api.get(admin, "/api/tenant/categories")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(3);
        assertThat(api.get(admin, "/api/tenant/courses?categoryId=" + ciencias)).hasStatusOk()
                .bodyJson().extractingPath("$.content[*].shortName").asArray().containsExactly("FIS101");
        assertThat(api.get(admin, "/api/tenant/courses?query=lit")).hasStatusOk()
                .bodyJson().extractingPath("$.totalElements").isEqualTo(1);
        assertThat(api.get(admin, "/api/tenant/courses")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(3);
    }

    @Test
    void duplicatesAndInvalidDatesAreRejected() {
        course("DUP1", null);
        assertThat(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"dup1\",\"fullName\":\"Otro\"}")).hasStatus(409);
        assertThat(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"FECHAS\",\"fullName\":\"X\",\"startAt\":\"2026-05-01T00:00:00Z\",\"endAt\":\"2026-04-01T00:00:00Z\"}")).hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"\",\"fullName\":\"X\"}")).hasStatus(422);
    }

    @Test
    void categoryWithContentCannotBeDeletedAndMovesKeepTheTreeConsistent() {
        String a = category("A", null);
        String b = category("B", a);
        String c = course("MOV1", b);
        assertThat(api.delete(admin, "/api/tenant/categories/" + a)).hasStatus(409);          // tiene hija
        assertThat(api.delete(admin, "/api/tenant/categories/" + b)).hasStatus(409);          // tiene un curso
        assertThat(api.post(admin, "/api/tenant/categories/" + a + "/move", "{\"parentId\":\"" + b + "\"}")).hasStatus(409); // ciclo
        assertThat(api.post(admin, "/api/tenant/categories/" + b + "/move", "{\"parentId\":null}")).hasStatusOk();
        assertThat(api.get(admin, "/api/tenant/courses?categoryId=" + a)).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(0);
        assertThat(api.post(admin, "/api/tenant/courses/" + c + "/move", "{\"categoryId\":\"" + a + "\"}")).hasStatusOk();
        assertThat(api.delete(admin, "/api/tenant/courses/" + c)).hasStatus(204);
        assertThat(api.delete(admin, "/api/tenant/categories/" + b)).hasStatus(204);
    }

    @Test
    void hiddenCoursesAndCategoriesAreInvisibleToOrdinaryUsers() {
        String hiddenCat = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Oculta\",\"visible\":false}"), "$.id");
        String inHidden = course("OCULTO1", hiddenCat);
        String open = course("ABIERTO1", null);
        api.createUser(admin, "alumno");
        String alumno = api.login("alumno", "ClaveUser123");

        assertThat(api.get(alumno, "/api/tenant/courses")).hasStatusOk()
                .bodyJson().extractingPath("$.content[*].shortName").asArray().containsExactly("ABIERTO1");
        assertThat(api.get(alumno, "/api/tenant/categories")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.get(alumno, "/api/tenant/courses/" + inHidden)).hasStatus(404);
        assertThat(api.get(alumno, "/api/tenant/courses/" + open)).hasStatusOk();
        assertThat(api.get(admin, "/api/tenant/courses/" + inHidden)).hasStatusOk();
        assertThat(api.get(admin, "/api/tenant/courses?includeHidden=true")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(2);
    }

    @Test
    void isHiddenIsStructuralAndIgnoresPermissions() {
        String hiddenCat = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Oculta\",\"visible\":false}"), "$.id");
        String childOfHidden = category("Hija", hiddenCat);
        String inHidden = course("OCULTOC", childOfHidden);
        String open = course("ABIERTOC", null);
        String hiddenCourse = TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"OCULTOV\",\"fullName\":\"Curso OCULTOV\",\"visible\":false}"), "$.id");

        TenantContext.runAs(t.tenantId(), () -> {
            assertThat(courses.isHidden(UUID.fromString(inHidden))).isTrue();
            assertThat(courses.isHidden(UUID.fromString(hiddenCourse))).isTrue();
            assertThat(courses.isHidden(UUID.fromString(open))).isFalse();
            assertThat(courses.isHidden(UUID.randomUUID())).isFalse();
            return null;
        });
    }

    @Test
    void ordinaryUsersCannotManageTheCatalog() {
        api.createUser(admin, "intruso");
        String u = api.login("intruso", "ClaveUser123");
        assertThat(api.post(u, "/api/tenant/categories", "{\"name\":\"X\"}")).hasStatus(403);
        assertThat(api.post(u, "/api/tenant/courses", "{\"shortName\":\"X\",\"fullName\":\"X\"}")).hasStatus(403);
    }

    @Test
    void coursesOfAnotherTenantAreNotFound() {
        String id = course("AISLADO", null);
        TestFixtures.ProvisionedTenant other = fixtures.provision("cat-o");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses/" + id)).hasStatus(404);
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(0);
        assertThat(otherApi.delete(otherAdmin, "/api/tenant/courses/" + id)).hasStatus(404);
    }
}
