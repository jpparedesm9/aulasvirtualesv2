package cloud.aulasvirtuales.lms.calendar.internal;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** RFC 5545 mínimo: un VEVENT con inicio en UTC, duración, SEQUENCE para que los calendarios actualicen el evento al reimportar, y plegado a 75 octetos. */
public final class IcsWriter {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private IcsWriter() { }

    public static String write(EventStore.Row e, String uidDomain, String publicUrl) {
        StringBuilder sb = new StringBuilder();
        line(sb, "BEGIN:VCALENDAR"); line(sb, "VERSION:2.0"); line(sb, "PRODID:-//Aulas Virtuales//Calendario//ES"); line(sb, "CALSCALE:GREGORIAN");
        line(sb, "METHOD:PUBLISH"); line(sb, "X-WR-TIMEZONE:" + e.timezone());
        line(sb, "BEGIN:VEVENT");
        line(sb, "UID:" + e.id() + "@" + uidDomain);
        line(sb, "DTSTAMP:" + UTC.format(e.updatedAt() != null ? e.updatedAt() : e.startsAt()));
        line(sb, "DTSTART:" + UTC.format(e.startsAt()));
        line(sb, "DURATION:PT" + e.durationMinutes() + "M");
        line(sb, "SEQUENCE:" + e.sequence());
        line(sb, "SUMMARY:" + escape(e.title()));
        if (e.description() != null && !e.description().isBlank()) line(sb, "DESCRIPTION:" + escape(e.description()));
        if ("ONLINE".equals(e.locationKind())) { line(sb, "URL:" + e.locationUrl()); line(sb, "LOCATION:" + escape(e.locationUrl())); }
        else line(sb, "LOCATION:" + escape(e.locationAddress()));
        if (publicUrl != null) line(sb, "X-ALT-DESC;FMTTYPE=text/plain:" + escape(publicUrl));
        line(sb, "END:VEVENT"); line(sb, "END:VCALENDAR");
        return sb.toString();
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\n").replace("\n", "\\n");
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
