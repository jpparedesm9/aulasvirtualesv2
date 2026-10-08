package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialSectionsFlowTest extends MaterialFlowSupport {

    @Test
    void teacherCreatesRenamesMovesAndDeletesSections() {
        String a = section("Unidad 1");
        section("Unidad 2");
        String c = section("Unidad 3");
        assertThat(sectionTitles(teacher)).containsExactly("Unidad 1", "Unidad 2", "Unidad 3");
        assertThat(sectionPositions(teacher)).containsExactly(0, 1, 2);

        assertThat(api.patch(teacher, "/api/tenant/sections/" + a, "{\"title\":\"Bienvenida\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.title").isEqualTo("Bienvenida");
        assertThat(api.patch(teacher, "/api/tenant/sections/" + a, "{\"title\":\"\"}")).hasStatus(422);
        assertThat(api.patch(teacher, "/api/tenant/sections/" + a, "{\"title\":\"   \"}")).hasStatus(422);

        assertThat(api.post(teacher, "/api/tenant/sections/" + c + "/move", "{\"position\":0}"))
                .hasStatusOk().bodyJson().extractingPath("$.position").isEqualTo(0);
        assertThat(sectionTitles(teacher)).containsExactly("Unidad 3", "Bienvenida", "Unidad 2");
        assertThat(api.post(teacher, "/api/tenant/sections/" + c + "/move", "{\"position\":99}")).hasStatusOk();
        assertThat(sectionTitles(teacher)).containsExactly("Bienvenida", "Unidad 2", "Unidad 3");

        assertThat(api.delete(teacher, "/api/tenant/sections/" + a)).hasStatus(204);
        assertThat(sectionPositions(teacher)).containsExactly(0, 1);
        assertThat(getMaterial(teacher, false)).hasStatusOk().bodyJson().extractingPath("$.canEdit").isEqualTo(true);
    }

    @Test
    void studentsCannotEditAndOnlySeePublishedContent() {
        section("Borrador");
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"X\"}")).hasStatus(403);
        var r = getMaterial(student, false);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.sections.length()").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.canEdit").isEqualTo(false);
        assertThat(getMaterial(teacher, true)).hasStatusOk().bodyJson().extractingPath("$.canEdit").isEqualTo(false);
    }

    @Test
    void outsidersAndOtherInstitutionsSeeNothing() {
        String s = section("Privada");
        assertThat(getMaterial(outsider, false)).hasStatus(403);
        TestFixtures.ProvisionedTenant other = fixtures.provision("mat2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses/" + courseId + "/material")).hasStatus(404);
        assertThat(otherApi.patch(otherAdmin, "/api/tenant/sections/" + s, "{\"title\":\"Robada\"}")).hasStatus(404);
    }

    @Test
    void hiddenCoursesAreNotFoundForStudents() {
        section("Unidad");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(getMaterial(student, false)).hasStatus(404);
        assertThat(getMaterial(teacher, false)).hasStatusOk();
    }

    @Test
    void concurrentMovesKeepPositionsDense() throws Exception {
        List<String> ids = List.of(section("A"), section("B"), section("C"), section("D"));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int round = 0; round < 12; round++) {
                String id = ids.get(round % ids.size());
                int to = (round * 3) % ids.size();
                results.add(pool.submit(() -> api.post(teacher, "/api/tenant/sections/" + id + "/move",
                        "{\"position\":%d}".formatted(to)).getResponse().getStatus()));
            }
            for (Future<Integer> f : results) assertThat(f.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(sectionPositions(teacher)).containsExactly(0, 1, 2, 3);
    }
}
