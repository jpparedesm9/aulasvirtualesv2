package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.Recurrence.Freq;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Días con ocurrencia de una regla, desde el día local de inicio (que siempre es la primera). Cada regla da como mucho un hueco por día.
 * {@code count} cuenta también los días excluidos (una clase suspendida no alarga la serie). Topes: 100 ocurrencias y 366 días.
 */
final class OccurrenceGenerator {
    static final int MAX_OCCURRENCES = 100;
    static final int MAX_DAYS = 366;
    private OccurrenceGenerator() { }

    static List<LocalDate> dates(Recurrence r, LocalDate start, Set<LocalDate> excluded) {
        validate(r, start);
        boolean byCount = r.count() != null;
        LocalDate limit = start.plusDays(MAX_DAYS);
        // Con fecha de fin se recorre hasta ella; con número de veces, hasta 10 años (count <= 100 ya acota el trabajo) y se rechaza si la última cae pasado el tope.
        LocalDate last = byCount ? start.plusYears(10) : r.until();
        int target = byCount ? r.count() : Integer.MAX_VALUE;
        List<LocalDate> out = new ArrayList<>();
        int produced = 0;
        for (LocalDate day : candidates(r, start, last)) {
            if (produced >= target) break;
            if (byCount && day.isAfter(limit)) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            produced++;
            if (produced > MAX_OCCURRENCES) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            if (!excluded.contains(day)) out.add(day);
        }
        if (byCount && produced < target) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
        return out;
    }

    /**
     * Huecos de la regla desde {@code start} anteriores a {@code day}, contando los excluidos (los mismos candidatos que {@link #dates}). Sirve
     * para que una regeneración sin regla nueva conserve el total planificado de una regla por {@code count}.
     */
    static int slotsBefore(Recurrence r, LocalDate start, LocalDate day) {
        return day.isAfter(start) ? candidates(r, start, day.minusDays(1)).size() : 0;
    }

    /** La hora de pared {@code time} del día {@code date} en {@code zone}; una hora inexistente (salto de verano) se corre hacia delante. */
    static Instant at(LocalDate date, LocalTime time, ZoneId zone) {
        return ZonedDateTime.of(date, time, zone).toInstant();
    }

    private static void validate(Recurrence r, LocalDate start) {
        boolean bad = r == null || r.freq() == null || r.interval() < 1 || r.interval() > 4
                || (r.freq() == Freq.WEEKLY) == r.weekdays().isEmpty()
                || (r.until() == null) == (r.count() == null)
                || (r.count() != null && (r.count() < 1 || r.count() > MAX_OCCURRENCES))
                || (r.until() != null && (r.until().isBefore(start) || r.until().isAfter(start.plusDays(MAX_DAYS))));
        if (bad) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
    }

    /** Días candidatos en orden, sin pasar de {@code last}. */
    private static List<LocalDate> candidates(Recurrence r, LocalDate start, LocalDate last) {
        List<LocalDate> out = new ArrayList<>();
        switch (r.freq()) {
            case DAILY -> { for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(r.interval())) out.add(d); }
            case WEEKLY -> {
                EnumSet<DayOfWeek> days = EnumSet.copyOf(r.weekdays());
                days.add(start.getDayOfWeek());
                for (LocalDate week = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); !week.isAfter(last); week = week.plusWeeks(r.interval())) {
                    for (DayOfWeek dow : days) {
                        LocalDate d = week.with(TemporalAdjusters.nextOrSame(dow));
                        if (!d.isBefore(start) && !d.isAfter(last)) out.add(d);
                    }
                }
            }
            case MONTHLY -> {
                int dom = start.getDayOfMonth();
                for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(r.interval())) {
                    if (dom <= m.lengthOfMonth()) {
                        LocalDate d = m.atDay(dom);
                        if (!d.isAfter(last)) out.add(d);
                    }
                }
            }
        }
        return out;
    }
}
