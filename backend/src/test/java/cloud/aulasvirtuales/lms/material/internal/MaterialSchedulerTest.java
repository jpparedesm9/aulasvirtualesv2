package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
}
