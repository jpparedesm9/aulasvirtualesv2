package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Nombres del informe de participación en aislamiento: el del archivo y la clave de orden (el escapado vive en shared/csv/CsvWriterTest). */
class ParticipationCsvNamesTest {

    @Test
    void slugKeepsOnlySafeCharactersAndIsBounded() {
        assertThat(ParticipationService.slug("Débate: ñandú \"ok\"/../x")).isEqualTo("debate-nandu-ok-x");
        assertThat(ParticipationService.slug("a\r\nSet-Cookie: x=1")).matches("[a-z0-9-]+").isEqualTo("a-set-cookie-x-1");
        assertThat(ParticipationService.slug("¡¡¡")).isEqualTo("actividad");
        assertThat(ParticipationService.slug(null)).isEqualTo("actividad");
        assertThat(ParticipationService.slug("x".repeat(500))).hasSize(40);
        assertThat(ParticipationService.slug("-".repeat(39) + "ab")).matches("[a-z0-9-]+").doesNotStartWith("-").doesNotEndWith("-");
    }

    @Test
    void nameKeyIgnoresAccentsCaseAndSpacing() {
        assertThat(ParticipationService.nameKey("  Ángel   PÉREZ ")).isEqualTo("angel perez");
    }
}
