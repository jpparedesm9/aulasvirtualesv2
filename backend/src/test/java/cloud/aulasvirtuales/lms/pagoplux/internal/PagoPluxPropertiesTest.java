package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** La pimienta del HMAC de la identificación es un secreto: la representación del registro puede acabar en un log y no debe llevarla. */
class PagoPluxPropertiesTest {

    @Test
    void toStringNeverPrintsThePepper() {
        PagoPluxProperties props = new PagoPluxProperties("pimienta-super-secreta", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200);

        String text = props.toString();

        assertThat(text).doesNotContain("pimienta-super-secreta").contains("hashPepper=***");
        // el resto de parámetros sí aparece: ayuda a diagnosticar
        assertThat(text).contains("requireIdentificationMatch=true").contains("intentTtl=PT2H").contains("settlingRetryAfter=PT2M")
                .contains("intentsPerHourCheckout=10").contains("intentsPerHourMembership=200");
    }

    @Test
    void intentCapsPerHourDefaultToTenForCheckoutAndTwoHundredForMembership() {
        // basta un valor cualquiera para que Spring construya el registro: el resto toma los @DefaultValue
        PagoPluxProperties defaults = new Binder(new MapConfigurationPropertySource(Map.of("app.pagoplux.hash-pepper", "x")))
                .bind("app.pagoplux", PagoPluxProperties.class).get();

        assertThat(defaults.intentsPerHourCheckout()).isEqualTo(10);
        assertThat(defaults.intentsPerHourMembership()).isEqualTo(200);
    }

    @Test
    void intentCapsPerHourCanBeOverriddenByConfiguration() {
        PagoPluxProperties props = new Binder(new MapConfigurationPropertySource(Map.of("app.pagoplux.intents-per-hour-checkout", "3",
                "app.pagoplux.intents-per-hour-membership", "50"))).bind("app.pagoplux", PagoPluxProperties.class).get();

        assertThat(props.intentsPerHourCheckout()).isEqualTo(3);
        assertThat(props.intentsPerHourMembership()).isEqualTo(50);
    }

    @Test
    void toStringOfAnUnsetPepperIsNotMaskedAsIfItWereSet() {
        assertThat(new PagoPluxProperties("", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200).toString()).contains("hashPepper=null");
        assertThat(new PagoPluxProperties(null, true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200).toString()).contains("hashPepper=null");
    }
}
