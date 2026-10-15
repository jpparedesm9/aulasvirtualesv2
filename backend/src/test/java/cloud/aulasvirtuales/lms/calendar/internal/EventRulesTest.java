package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EventRulesTest {
    @Test
    void acceptsIanaZones() {
        assertThat(EventRules.requireZone("America/Guayaquil")).isEqualTo("America/Guayaquil");
        assertThat(EventRules.requireZone("UTC")).isEqualTo("UTC");
    }

    /** java.time acepta estos identificadores, pero Intl del navegador no: el diálogo del evento fallaría para todos. */
    @ParameterizedTest
    @ValueSource(strings = { "Z", "GMT+5", "UTC+05:00", "Marte/Olympus", "" })
    void rejectsNonIanaZones(String tz) {
        assertThatThrownBy(() -> EventRules.requireZone(tz)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.EVENT_TIMEZONE_INVALID);
    }

    @ParameterizedTest
    @ValueSource(strings = { "Clase\nen vivo", "Clase\ren vivo", "Clase\r\nen vivo" })
    void titleRejectsLineBreaks(String title) {
        assertThatThrownBy(() -> EventRules.requireTitle(title)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }
}
