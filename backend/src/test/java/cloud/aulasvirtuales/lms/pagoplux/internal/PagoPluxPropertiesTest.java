package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** La pimienta del HMAC de la identificación es un secreto: la representación del registro puede acabar en un log y no debe llevarla. */
class PagoPluxPropertiesTest {

    @Test
    void toStringNeverPrintsThePepper() {
        PagoPluxProperties props = new PagoPluxProperties("pimienta-super-secreta", true, Duration.ofHours(2), Duration.ofMinutes(2));

        String text = props.toString();

        assertThat(text).doesNotContain("pimienta-super-secreta").contains("hashPepper=***");
        // el resto de parámetros sí aparece: ayuda a diagnosticar
        assertThat(text).contains("requireIdentificationMatch=true").contains("intentTtl=PT2H").contains("settlingRetryAfter=PT2M");
    }

    @Test
    void toStringOfAnUnsetPepperIsNotMaskedAsIfItWereSet() {
        assertThat(new PagoPluxProperties("", true, Duration.ofHours(2), Duration.ofMinutes(2)).toString()).contains("hashPepper=null");
        assertThat(new PagoPluxProperties(null, true, Duration.ofHours(2), Duration.ofMinutes(2)).toString()).contains("hashPepper=null");
    }
}
