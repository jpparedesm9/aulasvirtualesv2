package cloud.aulasvirtuales.lms.scorm.internal.track;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import org.junit.jupiter.api.Test;

class CmiTimeTest {

    @Test
    void parses12WithFractionTruncated() {
        assertThat(CmiTime.parse(ScormVersion.V12, "0001:30:05.5")).isEqualTo(5405);
    }

    @Test
    void parses2004IsoWithFractionTruncated() {
        assertThat(CmiTime.parse(ScormVersion.V2004, "PT1H30M5.5S")).isEqualTo(5405);
        assertThat(CmiTime.parse(ScormVersion.V2004, "P1DT1H")).isEqualTo(90000);
    }

    @Test
    void garbageIsMinusOne() {
        assertThat(CmiTime.parse(ScormVersion.V12, "abc")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V12, null)).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V12, " ")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V12, "00:-1:00")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V2004, "nope")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V2004, "P")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V2004, "PT")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V2004, "PT-5S")).isEqualTo(-1);
    }

    @Test
    void overflowIsMinusOne() {
        assertThat(CmiTime.parse(ScormVersion.V2004, "PT9999999999999999H")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V2004, "P99999999999999999D")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V2004, "PT99999999999999999999H")).isEqualTo(-1);
        assertThat(CmiTime.parse(ScormVersion.V12, "9999999999999999:00:00")).isEqualTo(-1);
    }

    @Test
    void formatRoundTrips() {
        assertThat(CmiTime.format(ScormVersion.V12, 5405)).isEqualTo("0001:30:05");
        assertThat(CmiTime.format(ScormVersion.V2004, 5405)).isEqualTo("PT1H30M5S");
        assertThat(CmiTime.format(ScormVersion.V2004, 0)).isEqualTo("PT0S");
        for (ScormVersion v : ScormVersion.values()) {
            for (long s : new long[] {0, 1, 59, 60, 3600, 5405, 90000, 400000}) {
                assertThat(CmiTime.parse(v, CmiTime.format(v, s))).isEqualTo(s);
            }
        }
    }
}
