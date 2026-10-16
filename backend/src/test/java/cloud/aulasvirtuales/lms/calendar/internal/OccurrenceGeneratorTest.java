package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.calendar.internal.Recurrence.Freq;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OccurrenceGeneratorTest {
    private static LocalDate d(String s) { return LocalDate.parse(s); }
    private static List<LocalDate> gen(Recurrence r, String start) { return OccurrenceGenerator.dates(r, d(start), Set.of()); }
    private static void invalid(Recurrence r, String start) {
        assertThatThrownBy(() -> gen(r, start)).isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.EVENT_RECURRENCE_INVALID);
    }

    @Test void dailyWithCount() {
        assertThat(gen(new Recurrence(Freq.DAILY, 1, Set.of(), null, 3), "2027-01-04")).containsExactly(d("2027-01-04"), d("2027-01-05"), d("2027-01-06"));
    }

    @Test void everyTwoDaysUntilInclusive() {
        assertThat(gen(new Recurrence(Freq.DAILY, 2, Set.of(), d("2027-01-08"), null), "2027-01-04"))
                .containsExactly(d("2027-01-04"), d("2027-01-06"), d("2027-01-08"));
    }

    @Test void weeklyOnTuesdayAndThursdayStartingTuesday() {
        var r = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), null, 4);
        assertThat(gen(r, "2027-01-05")).containsExactly(d("2027-01-05"), d("2027-01-07"), d("2027-01-12"), d("2027-01-14"));
    }

    @Test void weeklyAlwaysIncludesTheStartDay() {
        var r = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.THURSDAY), null, 3);
        assertThat(gen(r, "2027-01-05")).containsExactly(d("2027-01-05"), d("2027-01-07"), d("2027-01-12"));   // martes de inicio + jueves
    }

    @Test void everyTwoWeeks() {
        var r = new Recurrence(Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.MONDAY), null, 3);
        assertThat(gen(r, "2027-01-04")).containsExactly(d("2027-01-04"), d("2027-01-18"), d("2027-02-01"));
    }

    @Test void monthlyOnThe31stSkipsShortMonths() {
        assertThat(gen(new Recurrence(Freq.MONTHLY, 1, Set.of(), null, 4), "2027-01-31"))
                .containsExactly(d("2027-01-31"), d("2027-03-31"), d("2027-05-31"), d("2027-07-31"));
    }

    @Test void excludedDatesStillCountTowardsCount() {
        var r = new Recurrence(Freq.DAILY, 1, Set.of(), null, 3);
        assertThat(OccurrenceGenerator.dates(r, d("2027-01-04"), Set.of(d("2027-01-05")))).containsExactly(d("2027-01-04"), d("2027-01-06"));
    }

    @Test void wallTimeSurvivesDaylightSaving() {
        ZoneId ny = ZoneId.of("America/New_York");
        var r = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.SUNDAY), null, 3);
        List<Instant> at = gen(r, "2027-03-07").stream().map(x -> OccurrenceGenerator.at(x, LocalTime.of(18, 0), ny)).toList();
        assertThat(at).containsExactly(Instant.parse("2027-03-07T23:00:00Z"), Instant.parse("2027-03-14T22:00:00Z"), Instant.parse("2027-03-21T22:00:00Z"));
    }

    @Test void nonexistentLocalTimeMovesForward() {
        // 2027-03-28 02:30 no existe en Madrid (salta de 02:00 a 03:00)
        assertThat(OccurrenceGenerator.at(d("2027-03-28"), LocalTime.of(2, 30), ZoneId.of("Europe/Madrid"))).isEqualTo(Instant.parse("2027-03-28T01:30:00Z"));
    }

    @Test void limits() {
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), d("2027-07-23"), null), "2027-01-04");                      // ~200 días ⇒ más de 100 ocurrencias
        invalid(new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.MONDAY), d("2028-01-06"), null), "2027-01-04");  // más de 366 días
        invalid(new Recurrence(Freq.DAILY, 0, Set.of(), null, 3), "2027-01-04");
        invalid(new Recurrence(Freq.DAILY, 5, Set.of(), null, 3), "2027-01-04");
        invalid(new Recurrence(Freq.WEEKLY, 1, Set.of(), null, 3), "2027-01-04");                                    // semanal sin días
        invalid(new Recurrence(Freq.DAILY, 1, EnumSet.of(DayOfWeek.MONDAY), null, 3), "2027-01-04");                 // días fuera de semanal
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), d("2027-01-03"), null), "2027-01-04");                       // fin antes del inicio
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), d("2027-01-10"), 3), "2027-01-04");                          // ambos fines
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), null, null), "2027-01-04");                                  // ningún fin
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), null, 101), "2027-01-04");
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), null, 0), "2027-01-04");
        assertThat(gen(new Recurrence(Freq.DAILY, 1, Set.of(), null, 100), "2027-01-04")).hasSize(100);
    }

    @Test void countEndingPastTheYearIsRejected() {
        invalid(new Recurrence(Freq.MONTHLY, 1, Set.of(), null, 24), "2027-01-15");
        invalid(new Recurrence(Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.MONDAY), null, 30), "2027-01-04");
        invalid(new Recurrence(Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.WEDNESDAY), null, 55), "2027-01-04");              // la 55.ª cae en el día 378
    }

    @Test void countEndingExactlyOnDay366IsAccepted() {
        // lunes 2027-01-04 + 366 días = miércoles 2028-01-05; cada 2 semanas (lunes de inicio + miércoles): la 54.ª ocurrencia es ese día
        var r = new Recurrence(Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.WEDNESDAY), null, 54);
        List<LocalDate> dates = gen(r, "2027-01-04");
        assertThat(dates).hasSize(54);
        assertThat(dates.get(53)).isEqualTo(d("2028-01-05"));
    }

    @Test void withStartDayAddsTheStartWeekdayOnlyToWeekly() {
        var weekly = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.THURSDAY), null, 4).withStartDay(d("2027-01-05"));   // martes
        assertThat(weekly.weekdays()).containsExactlyInAnyOrder(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        var daily = new Recurrence(Freq.DAILY, 1, Set.of(), null, 4);
        assertThat(daily.withStartDay(d("2027-01-05"))).isEqualTo(daily);
    }

    @Test void slotsBeforeADayCountTheRuleCandidatesIncludingExcludedOnes() {
        var weekly = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), null, 6);   // desde el martes 3 de nov. de 2026
        assertThat(OccurrenceGenerator.slotsBefore(weekly, d("2026-11-03"), d("2026-11-03"))).isZero();
        assertThat(OccurrenceGenerator.slotsBefore(weekly, d("2026-11-03"), d("2026-11-10"))).isEqualTo(2);       // 3 y 5
        assertThat(OccurrenceGenerator.slotsBefore(weekly, d("2026-11-03"), d("2026-11-11"))).isEqualTo(3);       // y el 10
        assertThat(OccurrenceGenerator.slotsBefore(weekly, d("2026-11-03"), d("2026-11-01"))).isZero();
        assertThat(OccurrenceGenerator.slotsBefore(new Recurrence(Freq.MONTHLY, 1, Set.of(), null, 4), d("2027-01-31"), d("2027-05-31"))).isEqualTo(2);   // ene y mar
    }

    @Test void dayCodesRoundTrip() {
        assertThat(Recurrence.parseDays(List.of("MO", "TH"))).containsExactlyInAnyOrder(DayOfWeek.MONDAY, DayOfWeek.THURSDAY);
        assertThat(Recurrence.mask(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY))).isEqualTo(65);
        assertThat(Recurrence.fromMask(65)).containsExactlyInAnyOrder(DayOfWeek.MONDAY, DayOfWeek.SUNDAY);
        assertThat(new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.THURSDAY, DayOfWeek.MONDAY), null, 2).dayCodes()).containsExactly("MO", "TH");
        assertThatThrownBy(() -> Recurrence.parseDays(List.of("XX"))).isInstanceOf(DomainException.class);
    }
}
