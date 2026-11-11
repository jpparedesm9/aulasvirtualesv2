package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialSchedulerTest extends MaterialFlowSupport {

    @Autowired MaterialJobs jobs;
    @Autowired ApplicationEvents events;

    @Test
    void dueContentIsMaterializedOnceAndAnnounced() {
        String s = section("Semana 3");
        String l = link(s, "Guía", "https://example.org/guia");
        String later = link(s, "Más tarde", "https://example.org/despues");
        String soon = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + l + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + later + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        backdate("course_section", s);
        backdate("course_item", l);

        // Otra institución sin nada vencido: su tarea no toca lo de esta.
        assertThat(TenantContext.runAs(fixtures.provision("mat3").tenantId(), () -> jobs.publishDue())).isZero();
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("SCHEDULED");

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.publishDue())).isEqualTo(2);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("PUBLISHED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("PUBLISHED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[1].status").isEqualTo("SCHEDULED");
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);

        // Idempotente: una segunda ejecución no cambia nada ni repite el evento.
        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.publishDue())).isZero();
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);
    }

    @Test
    void scheduledMaterialIsNotPublishedWhileClosedAndIsPublishedAfterReopening() {
        String soon = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        String s = section("Semana 1");
        String l = link(s, "Guía", "https://example.org/guia");
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + l + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        // otro curso, sin periodo, con su ítem vencido: el cerrado no lo frena
        String open = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        String os = TenantApi.json(api.post(admin, "/api/tenant/courses/" + open + "/sections", "{\"title\":\"Abierta\"}"), "$.id");
        String ol = TenantApi.json(api.post(admin, "/api/tenant/sections/" + os + "/items",
                "{\"kind\":\"LINK\",\"title\":\"Abierto\",\"url\":\"https://example.org/abierto\"}"), "$.id");
        assertThat(api.put(admin, "/api/tenant/items/" + ol + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        backdate("course_section", s);
        backdate("course_item", l);
        backdate("course_item", ol);
        String period = closeCourse();

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.publishDue())).as("solo el ítem del curso abierto").isEqualTo(1);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("SCHEDULED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("SCHEDULED");
        assertThat(events.stream(ItemPublished.class).map(ItemPublished::itemId).map(UUID::toString)).containsExactly(ol);

        periodStatus(period, "ACTIVE");

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.publishDue())).isEqualTo(2);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("PUBLISHED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("PUBLISHED");
        assertThat(events.stream(ItemPublished.class).map(ItemPublished::itemId).map(UUID::toString)).containsExactly(ol, l);
    }
}
