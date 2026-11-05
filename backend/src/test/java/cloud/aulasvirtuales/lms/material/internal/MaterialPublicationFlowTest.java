package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialPublicationFlowTest extends MaterialFlowSupport {

    @Autowired ApplicationEvents events;

    List<Object> studentItems() { return TenantApi.json(getMaterial(student, false), "$.sections[*].items[*].title"); }

    @Test
    void publishedItemInDraftSectionStaysHidden() {
        String s = section("Unidad 1");
        String visible = link(s, "Visible", "https://example.org/1");
        link(s, "Borrador", "https://example.org/2");
        publishItem(visible);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections.length()").isEqualTo(0);
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[0].visibleToStudents").toString()).isEqualTo("false");

        publishSection(s);
        assertThat(studentItems()).containsExactly("Visible");
        assertThat(getMaterial(teacher, true)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(1);
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);

        assertThat(api.put(teacher, "/api/tenant/items/" + visible + "/publication", "{\"status\":\"DRAFT\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.publishAt").isNull();
        assertThat(studentItems()).isEmpty();
    }

    @Test
    void scheduledContentIsVisibleAsSoonAsItsDateArrives() {
        String s = section("Semana 2");
        String l = link(s, "Lectura", "https://example.org/lectura");
        String inOneHour = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour)))
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SCHEDULED");
        assertThat(api.put(teacher, "/api/tenant/items/" + l + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour)))
                .hasStatusOk();
        assertThat(studentItems()).isEmpty();

        backdate("course_section", s);
        backdate("course_item", l);
        assertThat(studentItems()).containsExactly("Lectura");                         // sin esperar a la tarea periódica
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("SCHEDULED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].visibleToStudents").isEqualTo(true);
    }

    @Test
    void schedulingRequiresAFutureDateAndOnlyEditorsPublish() {
        String s = section("Unidad");
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\"}")).hasStatus(422);
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"2020-01-01T00:00:00Z\"}")).hasStatus(422);
        assertThat(api.put(student, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(403);
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"PUBLISHED\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.publishAt").isNotNull();
    }

    @Test
    void itemSchedulingRequiresAFutureDateAndRepublishingDoesNotRepeatTheEvent() {
        String s = section("Unidad");
        String l = link(s, "Lectura", "https://example.org/l");
        assertThat(api.put(teacher, "/api/tenant/items/" + l + "/publication", "{\"status\":\"SCHEDULED\"}")).hasStatus(422);
        assertThat(api.put(teacher, "/api/tenant/items/" + l + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"2020-01-01T00:00:00Z\"}")).hasStatus(422);
        publishItem(l);
        publishItem(l);
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);
        assertThat(api.put(student, "/api/tenant/items/" + l + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(403);
        assertThat(api.put(outsider, "/api/tenant/items/" + l + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(403);
    }

    @Test
    void studentNeverSeesDraftOrScheduledTitlesNorCounts() throws Exception {
        String future = Instant.now().plus(2, ChronoUnit.HOURS).toString();
        String live = section("Unidad visible");
        String hiddenItem = link(live, "Item secreto borrador", "https://example.org/a");
        String scheduledItem = link(live, "Item secreto programado", "https://example.org/b");
        String shownItem = link(live, "Item publicado", "https://example.org/c");
        publishSection(live);
        publishItem(shownItem);
        assertThat(api.put(teacher, "/api/tenant/items/" + scheduledItem + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(future))).hasStatusOk();
        String draft = section("Seccion secreta borrador");
        publishItem(link(draft, "Item en seccion borrador", "https://example.org/d"));
        String scheduled = section("Seccion secreta programada");
        link(scheduled, "Item en seccion programada", "https://example.org/e");
        assertThat(api.put(teacher, "/api/tenant/sections/" + scheduled + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(future))).hasStatusOk();

        for (boolean viewAs : new boolean[] {false, true}) {
            String body = getMaterial(student, viewAs).getResponse().getContentAsString();
            assertThat(body).contains("Unidad visible", "Item publicado")
                    .doesNotContain("secreto", "Item en seccion", hiddenItem, scheduledItem, draft);
        }
        // la unidad programada a futuro llega solo como marcador bloqueado (sin ítems); el borrador no llega
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections.length()").isEqualTo(2);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(1);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections[1].id").isEqualTo(scheduled);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections[1].visibleToStudents").isEqualTo(false);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections[1].items.length()").isEqualTo(0);
        // el docente sí ve todo, y la vista de estudiante del docente coincide con la del estudiante
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections.length()").isEqualTo(3);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(3);
        assertThat(getMaterial(teacher, true).getResponse().getContentAsString().replace("\"canEdit\":false", ""))
                .isEqualTo(getMaterial(student, false).getResponse().getContentAsString().replace("\"canEdit\":false", ""));
    }

    @Test
    void otherInstitutionsAndTeachersOfOtherCoursesCannotTouchItemsNorPublication() {
        String s = section("A");
        String l = link(s, "Uno", "https://example.org/1");
        String course2 = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        String otherTeacherId = api.createUser(admin, "profe2");
        assertThat(api.post(admin, "/api/tenant/courses/" + course2 + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(otherTeacherId))).hasStatus(201);
        String teacher2 = api.login("profe2", "ClaveUser123");
        String move = "{\"sectionId\":\"%s\",\"position\":0}".formatted(s);

        assertThat(api.patch(teacher2, "/api/tenant/items/" + l, "{\"title\":\"X\"}")).hasStatus(403);
        assertThat(api.post(teacher2, "/api/tenant/items/" + l + "/move", move)).hasStatus(403);
        assertThat(api.delete(teacher2, "/api/tenant/items/" + l)).hasStatus(403);
        assertThat(api.put(teacher2, "/api/tenant/items/" + l + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(403);
        assertThat(api.put(teacher2, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(403);

        TestFixtures.ProvisionedTenant other = fixtures.provision("mat4");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.patch(otherAdmin, "/api/tenant/items/" + l, "{\"title\":\"X\"}")).hasStatus(404);
        assertThat(otherApi.post(otherAdmin, "/api/tenant/items/" + l + "/move", move)).hasStatus(404);
        assertThat(otherApi.delete(otherAdmin, "/api/tenant/items/" + l)).hasStatus(404);
        assertThat(otherApi.put(otherAdmin, "/api/tenant/items/" + l + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(404);
        assertThat(otherApi.put(otherAdmin, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(404);

        assertThat(itemTitles(teacher, s)).containsExactly("Uno");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("DRAFT");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("DRAFT");
    }
}
