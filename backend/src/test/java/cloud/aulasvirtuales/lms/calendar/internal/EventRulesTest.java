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

    @Test
    void meetingProviderIsOptionalAndOnlineOnly() {
        assertThat(EventRules.requireMeetingProvider(null, "IN_PERSON")).isNull();
        assertThat(EventRules.requireMeetingProvider("", "IN_PERSON")).isNull();
        assertThat(EventRules.requireMeetingProvider("REALTIMEKIT", "ONLINE")).isEqualTo("REALTIMEKIT");
        assertThatThrownBy(() -> EventRules.requireMeetingProvider("REALTIMEKIT", "IN_PERSON")).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.EVENT_LOCATION_INVALID);
        assertThatThrownBy(() -> EventRules.requireMeetingProvider("ZOOM", "ONLINE")).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.EVENT_LOCATION_INVALID);
    }

    @Test
    void platformIsAcceptedAndNexoraIsAccepted() {
        assertThat(EventRules.requireMeetingProvider("PLATFORM", "ONLINE")).isEqualTo("PLATFORM");
        assertThat(EventRules.requireMeetingProvider("NEXORA", "ONLINE")).isEqualTo("NEXORA");
        assertThat(EventRules.requireMeetingProvider("REALTIMEKIT", "ONLINE")).isEqualTo("REALTIMEKIT");
        for (String p : new String[] { "PLATFORM", "NEXORA" }) {
            assertThatThrownBy(() -> EventRules.requireMeetingProvider(p, "IN_PERSON")).isInstanceOf(DomainException.class)
                    .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.EVENT_LOCATION_INVALID);
        }
        // case matters: the stored value is checked by a CHECK constraint
        assertThatThrownBy(() -> EventRules.requireMeetingProvider("nexora", "ONLINE")).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.EVENT_LOCATION_INVALID);
    }

    @ParameterizedTest
    @ValueSource(strings = { "Clase\nen vivo", "Clase\ren vivo", "Clase\r\nen vivo" })
    void titleRejectsLineBreaks(String title) {
        assertThatThrownBy(() -> EventRules.requireTitle(title)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }
}
