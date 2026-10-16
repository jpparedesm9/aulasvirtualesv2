package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Regla de una serie: frecuencia, intervalo 1–4, días (solo semanal) y fin por fecha local inclusiva o por número de veces. */
public record Recurrence(Freq freq, int interval, Set<DayOfWeek> weekdays, LocalDate until, Integer count) {
    public enum Freq { DAILY, WEEKLY, MONTHLY }

    private static final List<String> CODES = List.of("MO", "TU", "WE", "TH", "FR", "SA", "SU");
    private static final Map<String, DayOfWeek> BY_CODE = Map.of("MO", DayOfWeek.MONDAY, "TU", DayOfWeek.TUESDAY, "WE", DayOfWeek.WEDNESDAY,
            "TH", DayOfWeek.THURSDAY, "FR", DayOfWeek.FRIDAY, "SA", DayOfWeek.SATURDAY, "SU", DayOfWeek.SUNDAY);

    public Recurrence {
        weekdays = weekdays == null || weekdays.isEmpty() ? Set.of() : Set.copyOf(weekdays);
    }

    /** Lunes=1 … domingo=64 (columna {@code event_series.weekdays}); vacío ⇒ null. */
    public static Integer mask(Set<DayOfWeek> days) {
        if (days == null || days.isEmpty()) return null;
        int m = 0;
        for (DayOfWeek d : days) m |= 1 << (d.getValue() - 1);
        return m;
    }

    public static Set<DayOfWeek> fromMask(Integer mask) {
        if (mask == null) return Set.of();
        EnumSet<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (DayOfWeek d : DayOfWeek.values()) if ((mask & (1 << (d.getValue() - 1))) != 0) out.add(d);
        return out;
    }

    /** "MO".."SU" ⇒ días; nulo o vacío ⇒ vacío; código desconocido ⇒ 422. */
    public static Set<DayOfWeek> parseDays(List<String> codes) {
        if (codes == null || codes.isEmpty()) return Set.of();
        EnumSet<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (String c : codes) {
            DayOfWeek d = c == null ? null : BY_CODE.get(c);
            if (d == null) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            out.add(d);
        }
        return out;
    }

    /** Semanal: la regla con el día de inicio entre sus días (así la máscara guardada siempre lo contiene); diaria y mensual no cambian. */
    public Recurrence withStartDay(LocalDate start) {
        if (freq != Freq.WEEKLY) return this;
        EnumSet<DayOfWeek> days = weekdays.isEmpty() ? EnumSet.noneOf(DayOfWeek.class) : EnumSet.copyOf(weekdays);
        days.add(start.getDayOfWeek());
        return new Recurrence(freq, interval, days, until, count);
    }

    /** Días en orden de lunes a domingo, como códigos ("MO", "TH"). */
    public List<String> dayCodes() {
        return weekdays.stream().sorted().map(d -> CODES.get(d.getValue() - 1)).toList();
    }
}
