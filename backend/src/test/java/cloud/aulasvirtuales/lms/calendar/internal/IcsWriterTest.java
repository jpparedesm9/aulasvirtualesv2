package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IcsWriterTest {
    private static EventStore.Row row(String title, String description, String kind, String url, String address) {
        return new EventStore.Row(UUID.fromString("00000000-0000-0000-0000-000000000001"), null, title, description, Instant.parse("2026-11-03T15:00:00Z"),
                90, "America/Guayaquil", kind, url, address, null, UUID.randomUUID(), Instant.parse("2026-10-15T00:00:00Z"), Instant.parse("2026-10-16T00:00:00Z"), 2, null, null, null, false, null, null, null, null, null);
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
                .contains("LOCATION:https://zoom.us/j/1\r\n")
                .endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n");
        // Una sola propiedad URL estándar, la de la ficha del evento en la plataforma (el enlace de la reunión va en LOCATION);
        // X-ALT-DESC no: Outlook la toma por el cuerpo alternativo y oculta la descripción.
        String unfolded = ics.replace("\r\n ", "");
        assertThat(unfolded).contains("URL:https://demo.aulasvirtuales.cloud/calendar?evento=00000000-0000-0000-0000-000000000001\r\n")
                .doesNotContain("X-ALT-DESC");
        assertThat(unfolded.split("\r\n")).filteredOn(l -> l.startsWith("URL")).hasSize(1);
    }

    @Test
    void onlineEventWithoutPublicUrlKeepsTheMeetingAsUrl() {
        String ics = IcsWriter.write(row("Clase", "", "ONLINE", "https://zoom.us/j/1", null), "d", null);
        assertThat(ics).contains("URL:https://zoom.us/j/1\r\n").contains("LOCATION:https://zoom.us/j/1\r\n");
    }

    @Test
    void inPersonEventLinksToThePlatform() {
        String ics = IcsWriter.write(row("Taller", "", "IN_PERSON", null, "Aula 204"), "d", "https://d/calendar?evento=1");
        assertThat(ics).contains("URL:https://d/calendar?evento=1\r\n").contains("LOCATION:Aula 204\r\n").doesNotContain("X-ALT-DESC");
    }

    @Test
    void bareCarriageReturnIsEscapedAsALineBreak() {
        assertThat(IcsWriter.escape("a\rb")).isEqualTo("a\\nb");
        assertThat(IcsWriter.escape("a\r\nb\nc")).isEqualTo("a\\nb\\nc");
        String ics = IcsWriter.write(row("Clase", "Línea 1\rLínea 2", "IN_PERSON", null, "Aula\r1"), "d", null);
        assertThat(ics).contains("DESCRIPTION:Línea 1\\nLínea 2\r\n").contains("LOCATION:Aula\\n1\r\n");
        assertThat(ics.replace("\r\n", "")).doesNotContain("\r").doesNotContain("\n");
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

    @Test
    void writeAllPutsOneVeventPerRowInOneCalendar() {
        var a = row("Clase", "", "ONLINE", "https://zoom.us/j/1", null);
        var b = new EventStore.Row(UUID.fromString("00000000-0000-0000-0000-000000000002"), null, "Clase", "", Instant.parse("2026-11-10T15:00:00Z"),
                90, "America/Guayaquil", "ONLINE", "https://zoom.us/j/1", null, null, a.createdBy(), a.createdAt(), a.updatedAt(), 0, null, null, null, false, null, null, null, null, null);
        String ics = IcsWriter.writeAll(List.of(a, b), "x.test", r -> "https://x.test/calendar?evento=" + r.id());
        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\n").endsWith("END:VCALENDAR\r\n");
        assertThat(ics.split("BEGIN:VEVENT", -1)).hasSize(3);
        assertThat(ics.split("BEGIN:VCALENDAR", -1)).hasSize(2);
        assertThat(ics).contains("DTSTART:20261103T150000Z").contains("DTSTART:20261110T150000Z")
                .contains("UID:00000000-0000-0000-0000-000000000001@x.test").contains("UID:00000000-0000-0000-0000-000000000002@x.test")
                .contains("URL:https://x.test/calendar?evento=00000000-0000-0000-0000-000000000002");
        // Un solo evento sale igual que con write.
        assertThat(IcsWriter.writeAll(List.of(a), "x.test", r -> "https://x.test/calendar?evento=" + r.id()))
                .isEqualTo(IcsWriter.write(a, "x.test", "https://x.test/calendar?evento=" + a.id()));
    }

    @Test
    void writeFeedNamesTheCalendarAndKeepsEachVevent() {
        var a = row("Clase", "", "ONLINE", "https://zoom.us/j/1", null);
        var b = new EventStore.Row(UUID.fromString("00000000-0000-0000-0000-000000000002"), null, "Taller", "", Instant.parse("2026-11-10T15:00:00Z"),
                60, "UTC", "IN_PERSON", null, "Aula 1", null, a.createdBy(), a.createdAt(), a.updatedAt(), 0, null, null, null, false, null, null, null, null, null);
        String ics = IcsWriter.writeFeed(List.of(a, b), "x.test", "Colegio San José, sede; norte", "Europe/Madrid",
                r -> "https://x.test/calendar?evento=" + r.id());
        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n").endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n")
                .contains("X-WR-CALNAME:Colegio San José\\, sede\\; norte\r\n").contains("X-WR-TIMEZONE:Europe/Madrid\r\n");
        assertThat(ics.split("BEGIN:VEVENT", -1)).hasSize(3);
        assertThat(ics).contains("UID:00000000-0000-0000-0000-000000000001@x.test\r\n").contains("UID:00000000-0000-0000-0000-000000000002@x.test\r\n")
                .contains("SEQUENCE:2\r\n").contains("SEQUENCE:0\r\n");
        // El VEVENT es el mismo que el del .ics de un evento.
        String single = IcsWriter.write(a, "x.test", "https://x.test/calendar?evento=" + a.id());
        assertThat(ics).contains(single.substring(single.indexOf("BEGIN:VEVENT"), single.indexOf("END:VCALENDAR")));
    }

    @Test
    void writeFeedWithoutRowsIsAnEmptyCalendar() {
        String ics = IcsWriter.writeFeed(List.of(), "x.test", "Demo", "UTC", r -> "https://x.test/calendar?evento=" + r.id());
        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\n").contains("X-WR-CALNAME:Demo\r\n").contains("X-WR-TIMEZONE:UTC\r\n")
                .doesNotContain("BEGIN:VEVENT").endsWith("END:VCALENDAR\r\n");
    }
}
