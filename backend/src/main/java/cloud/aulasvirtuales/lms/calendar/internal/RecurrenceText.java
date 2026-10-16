package cloud.aulasvirtuales.lms.calendar.internal;

import java.util.List;
import java.util.Map;

/** Resumen en español de una regla para el texto de los avisos («cada semana (lu, ju)»). */
final class RecurrenceText {
    private static final Map<String, String> DAYS = Map.of("MO", "lu", "TU", "ma", "WE", "mi", "TH", "ju", "FR", "vi", "SA", "sá", "SU", "do");
    private RecurrenceText() { }

    static String es(Recurrence r) {
        String unit = switch (r.freq()) {
            case DAILY -> r.interval() == 1 ? "cada día" : "cada " + r.interval() + " días";
            case WEEKLY -> r.interval() == 1 ? "cada semana" : "cada " + r.interval() + " semanas";
            case MONTHLY -> r.interval() == 1 ? "cada mes" : "cada " + r.interval() + " meses";
        };
        if (r.freq() != Recurrence.Freq.WEEKLY) return unit;
        List<String> days = r.dayCodes().stream().map(DAYS::get).toList();
        return unit + " (" + String.join(", ", days) + ")";
    }
}
