package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class SeriesStoreTest extends AbstractIntegrationTest {
    @Autowired SeriesStore series;
    @Autowired EventStore events;
    @Autowired TransactionTemplate tx;
    @Autowired TestFixtures fixtures;

    private EventStore.Row occurrence(UUID seriesId, String startsAt, String day, boolean detached) {
        return new EventStore.Row(null, null, "Clase", "", Instant.parse(startsAt), 60, "America/Guayaquil", "ONLINE", "https://zoom.us/j/1", null,
                null, UUID.randomUUID(), null, null, 0, null, seriesId, LocalDate.parse(day), detached, null, null, null, null, null);
    }

    @Test
    void storesRuleAndOccurrences() {
        var t = fixtures.provision("ser");
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> {
            var rule = new Recurrence(Recurrence.Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), null, 6);
            UUID id = series.insert(null, rule, "America/Guayaquil", LocalDate.parse("2026-11-03"), UUID.randomUUID(), null, null);
            var saved = series.find(id).orElseThrow();
            assertThat(saved.rule()).isEqualTo(rule);
            assertThat(saved.startDate()).isEqualTo(LocalDate.parse("2026-11-03"));
            assertThat(saved.excludedDates()).isEmpty();

            // Regenerar cambia la regla, la zona y el día del ancla.
            var daily = new Recurrence(Recurrence.Freq.DAILY, 1, null, LocalDate.parse("2026-11-30"), null);
            series.updateRule(id, daily, "Europe/Madrid", LocalDate.parse("2026-11-10"));
            var regenerated = series.find(id).orElseThrow();
            assertThat(regenerated.rule()).isEqualTo(daily);
            assertThat(regenerated.timezone()).isEqualTo("Europe/Madrid");
            assertThat(regenerated.startDate()).isEqualTo(LocalDate.parse("2026-11-10"));
            series.updateRule(id, rule, "America/Guayaquil", LocalDate.parse("2026-11-03"));

            events.insert(occurrence(id, "2026-11-03T15:00:00Z", "2026-11-03", false));
            UUID keep = events.insert(occurrence(id, "2026-11-05T15:00:00Z", "2026-11-05", true));
            events.insert(occurrence(id, "2026-11-17T15:00:00Z", "2026-11-17", false));
            events.insert(occurrence(id, "2026-11-19T15:00:00Z", "2026-11-19", false));
            Instant now = Instant.parse("2026-11-04T00:00:00Z");
            assertThat(events.futureOfSeries(id, now)).extracting(EventStore.Row::seriesDate)
                    .containsExactly(LocalDate.parse("2026-11-05"), LocalDate.parse("2026-11-17"), LocalDate.parse("2026-11-19"));
            assertThat(events.allOfSeries(id)).hasSize(4);
            UUID seventeenth = events.futureOfSeries(id, now).get(1).id();
            assertThat(events.deleteFutureOfSeries(id, now, true, seventeenth)).isEqualTo(1);   // borra el 19: la desprendida y la conservada se quedan
            assertThat(events.countOfSeries(id)).isEqualTo(3);
            assertThat(events.deleteFutureOfSeries(id, now, false, null)).isEqualTo(2);        // ahora sí las futuras (incluida la desprendida)
            assertThat(events.lastOfSeries(id).orElseThrow().seriesDate()).isEqualTo(LocalDate.parse("2026-11-03"));
            assertThat(keep).isNotNull();

            series.addExcluded(id, LocalDate.parse("2026-11-10"));
            series.addExcluded(id, LocalDate.parse("2026-11-10"));                              // idempotente
            assertThat(series.lockForUpdate(id).orElseThrow().excludedDates()).containsExactly(LocalDate.parse("2026-11-10"));

            series.endAt(id, LocalDate.parse("2026-11-03"));
            assertThat(series.find(id).orElseThrow().rule().until()).isEqualTo(LocalDate.parse("2026-11-03"));
            assertThat(series.find(id).orElseThrow().rule().count()).isNull();

            assertThat(series.delete(id)).isTrue();
            assertThat(events.countOfSeries(id)).isZero();                                      // cascada
        }));
    }
}
