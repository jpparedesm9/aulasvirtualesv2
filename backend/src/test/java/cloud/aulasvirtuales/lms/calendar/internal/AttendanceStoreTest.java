package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Respuestas por usuario y evento: crear, cambiar, borrar y el agregado de una lista. */
class AttendanceStoreTest extends AbstractIntegrationTest {
    @Autowired AttendanceStore store;
    @Autowired EventStore events;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;
    TestFixtures.ProvisionedTenant t; UUID ana, beto;

    @BeforeEach
    void seed() {
        t = fixtures.provision("attst");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
    }

    /** Como EventStoreTest: cada llamada al almacén abre su transacción con el tenant fijado. */
    private <T> T inTenant(java.util.function.Supplier<T> body) {
        return TenantContext.runAs(t.tenantId(), body);
    }

    private UUID event() {
        return events.insert(new EventStore.Row(null, null, "Clase", "", Instant.parse("2026-11-03T15:00:00Z"), 60, "UTC", "ONLINE",
                "https://zoom.us/j/1", null, null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, null, null, null));
    }

    @Test
    void upsertChangesTheAnswerAndSummariesAggregateAListInOneGo() {
        inTenant(() -> {
            UUID e1 = event(), e2 = event(), e3 = event();
            store.upsert(List.of(e1, e2), ana, "GOING", Instant.parse("2026-10-20T10:00:00Z"));
            store.upsert(List.of(e1), beto, "NOT_GOING", Instant.parse("2026-10-20T10:00:00Z"));
            store.upsert(List.of(e2), ana, "NOT_GOING", Instant.parse("2026-10-21T10:00:00Z"));   // cambia la respuesta
            var s = store.summaries(List.of(e1, e2, e3), ana);
            assertThat(s.get(e1)).isEqualTo(new AttendanceStore.Summary(1, 1, "GOING"));
            assertThat(s.get(e2)).isEqualTo(new AttendanceStore.Summary(0, 1, "NOT_GOING"));
            assertThat(s).doesNotContainKey(e3);
            assertThat(store.summaries(List.of(e1), beto).get(e1).mine()).isEqualTo("NOT_GOING");
            assertThat(store.responses(e2)).extracting(AttendanceStore.Response::respondedAt).containsExactly(Instant.parse("2026-10-21T10:00:00Z"));
            assertThat(store.delete(List.of(e1, e2), ana)).isEqualTo(2);
            assertThat(store.summaries(List.of(e1, e2), ana).get(e1)).isEqualTo(new AttendanceStore.Summary(0, 1, null));
            assertThat(store.summaries(List.of(), ana)).isEmpty();
            return null;
        });
    }
}
