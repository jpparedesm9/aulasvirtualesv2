package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IcsWriterTest {
    private static EventStore.Row row(String title, String description, String kind, String url, String address) {
        return new EventStore.Row(UUID.fromString("00000000-0000-0000-0000-000000000001"), null, title, description, Instant.parse("2026-11-03T15:00:00Z"),
                90, "America/Guayaquil", kind, url, address, null, UUID.randomUUID(), Instant.parse("2026-10-15T00:00:00Z"), Instant.parse("2026-10-16T00:00:00Z"), 2, null);
    }

    @Test
    void writesRfc5545WithUtcStartDurationAndEscapedText() {
        String ics = IcsWriter.write(row("Clase; en vivo", "Línea 1\nLínea 2, con coma", "ONLINE", "https://zoom.us/j/1", null), "demo.aulasvirtuales.cloud",
                "https://demo.aulasvirtuales.cloud/calendar?evento=00000000-0000-0000-0000-000000000001");
        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Aulas Virtuales//Calendario//ES\r\n");
        assertThat(ics).contains("X-WR-TIMEZONE:America/Guayaquil\r\n").contains("BEGIN:VEVENT\r\n")
                .contains("UID:00000000-0000-0000-0000-000000000001@demo.aulasvirtuales.cloud\r\n")
                .contains("DTSTAMP:20261016T000000Z\r\n").contains("DTSTART:20261103T150000Z\r\n").contains("DURATION:PT90M\r\n").contains("SEQUENCE:2\r\n")
                .contains("SUMMARY:Clase\\; en vivo\r\n").contains("DESCRIPTION:Línea 1\\nLínea 2\\, con coma\r\n")
                .contains("URL:https://zoom.us/j/1\r\n").contains("LOCATION:https://zoom.us/j/1\r\n")
                .endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n");
    }

    @Test
    void inPersonUsesAddressAsLocationAndNoUrlLine() {
        String ics = IcsWriter.write(row("Taller", "", "IN_PERSON", null, "Aula 204, campus norte"), "d", null);
        assertThat(ics).contains("LOCATION:Aula 204\\, campus norte\r\n").doesNotContain("URL:").doesNotContain("DESCRIPTION:");
    }

    @Test
    void foldsLinesLongerThan75Octets() {
        String ics = IcsWriter.write(row("T".repeat(200), "", "IN_PERSON", null, "Aula"), "d", null);
        assertThat(ics).contains("SUMMARY:" + "T".repeat(67) + "\r\n " + "T".repeat(74) + "\r\n ");
    }
}
