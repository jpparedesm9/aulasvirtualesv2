package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.Validation;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.IgnoreTopLevelConverterNotFoundBindHandler;
import org.springframework.boot.context.properties.bind.validation.ValidationBindHandler;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;

/** La pimienta del HMAC de la identificación es un secreto: la representación del registro puede acabar en un log y no debe llevarla. */
class PagoPluxPropertiesTest {

    @Test
    void toStringNeverPrintsThePepper() {
        PagoPluxProperties props = new PagoPluxProperties("pimienta-super-secreta", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30));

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
        assertThat(new PagoPluxProperties("", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30)).toString()).contains("hashPepper=null");
        assertThat(new PagoPluxProperties(null, true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30)).toString()).contains("hashPepper=null");
    }

    @Test
    void perReferenceCapAndStuckThresholdsHaveDefaults() {
        PagoPluxProperties defaults = new Binder(new MapConfigurationPropertySource(Map.of("app.pagoplux.hash-pepper", "x")))
                .bind("app.pagoplux", PagoPluxProperties.class).get();

        assertThat(defaults.intentsPerHourPerRef()).isEqualTo(5);
        assertThat(defaults.stuckClaimedAfter()).isEqualTo(Duration.ofMinutes(15));
        assertThat(defaults.stuckSettlingAfter()).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void capsBelowOneAreRejected() {
        for (String cap : new String[] {"intents-per-hour-checkout", "intents-per-hour-membership", "intents-per-hour-per-ref"}) {
            Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("app.pagoplux." + cap, "0")));
            ValidationBindHandler validating = new ValidationBindHandler(new IgnoreTopLevelConverterNotFoundBindHandler(),
                    new SpringValidatorAdapter(Validation.buildDefaultValidatorFactory().getValidator()));
            assertThatThrownBy(() -> binder.bind("app.pagoplux", Bindable.of(PagoPluxProperties.class), validating)).as(cap).isInstanceOf(BindException.class);
        }
    }
}
