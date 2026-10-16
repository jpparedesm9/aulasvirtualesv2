package cloud.aulasvirtuales.lms.calendar.internal;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Function;

/** RFC 5545 mínimo: un VEVENT con inicio en UTC, duración, SEQUENCE para que los calendarios actualicen el evento al reimportar, y plegado a 75 octetos. */
public final class IcsWriter {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private IcsWriter() { }

    public static String write(EventStore.Row e, String uidDomain, String publicUrl) {
        StringBuilder sb = new StringBuilder();
        header(sb, e.timezone());
        vevent(sb, e, uidDomain, publicUrl);
        line(sb, "END:VCALENDAR");
        return sb.toString();
    }

    /** Un solo calendario con un VEVENT por fila (la serie): {@code publicUrl} da la ficha de cada una; la zona de cabecera es la de la primera. */
    public static String writeAll(List<EventStore.Row> rows, String uidDomain, Function<EventStore.Row, String> publicUrl) {
        StringBuilder sb = new StringBuilder();
        header(sb, rows.get(0).timezone());
        for (EventStore.Row e : rows) vevent(sb, e, uidDomain, publicUrl.apply(e));
        line(sb, "END:VCALENDAR");
        return sb.toString();
    }

    /**
     * El feed de suscripción: la cabecera de {@link #write} con la zona del usuario y el nombre del calendario, y un VEVENT por fila con el
     * mismo formato. Sin filas es un calendario válido y vacío.
     */
    public static String writeFeed(List<EventStore.Row> rows, String uidDomain, String calendarName, String timezone,
                                   Function<EventStore.Row, String> publicUrl) {
        StringBuilder sb = new StringBuilder();
        header(sb, timezone);
        line(sb, "X-WR-CALNAME:" + escape(calendarName));
        for (EventStore.Row e : rows) vevent(sb, e, uidDomain, publicUrl.apply(e));
        line(sb, "END:VCALENDAR");
        return sb.toString();
    }

    private static void header(StringBuilder sb, String timezone) {
        line(sb, "BEGIN:VCALENDAR"); line(sb, "VERSION:2.0"); line(sb, "PRODID:-//Aulas Virtuales//Calendario//ES"); line(sb, "CALSCALE:GREGORIAN");
        line(sb, "METHOD:PUBLISH"); line(sb, "X-WR-TIMEZONE:" + timezone);
    }

    private static void vevent(StringBuilder sb, EventStore.Row e, String uidDomain, String publicUrl) {
        line(sb, "BEGIN:VEVENT");
        line(sb, "UID:" + e.id() + "@" + uidDomain);
        line(sb, "DTSTAMP:" + UTC.format(e.updatedAt() != null ? e.updatedAt() : e.startsAt()));
        line(sb, "DTSTART:" + UTC.format(e.startsAt()));
        line(sb, "DURATION:PT" + e.durationMinutes() + "M");
        line(sb, "SEQUENCE:" + e.sequence());
        line(sb, "SUMMARY:" + escape(e.title()));
        if (e.description() != null && !e.description().isBlank()) line(sb, "DESCRIPTION:" + escape(e.description()));
        boolean online = "ONLINE".equals(e.locationKind());
        line(sb, "LOCATION:" + escape(online ? e.locationUrl() : e.locationAddress()));
        // URL (RFC 5545 §3.8.4.6) admite un solo valor: la ficha del evento en la plataforma; sin ella, el enlace de la reunión.
        String url = publicUrl != null ? publicUrl : (online ? e.locationUrl() : null);
        if (url != null) line(sb, "URL:" + url);
        line(sb, "END:VEVENT");
    }

    static String escape(String s) {
        // CRLF y CR suelto pasan a LF antes del escape: un \r crudo cortaría la línea del contenido.
        return s.replace("\r\n", "\n").replace("\r", "\n")
                .replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n");
    }

    /** Plegado (RFC 5545 §3.1): líneas de 75 octetos como máximo; la continuación empieza con un espacio (que cuenta en los 75). */
    static void line(StringBuilder sb, String content) {
        int start = 0; boolean first = true;
        while (true) {
            int budget = first ? 75 : 74; int end = start; int octets = 0;
            while (end < content.length()) {
                int cp = content.codePointAt(end); int n = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
                if (octets + n > budget) break;
                octets += n; end += Character.charCount(cp);
            }
            sb.append(first ? "" : " ").append(content, start, end).append("\r\n");
            if (end >= content.length()) return;
            start = end; first = false;
        }
    }
}
