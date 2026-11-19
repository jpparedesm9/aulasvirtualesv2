package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Importes del Paybox: dólares con dos decimales a partir de centavos, siempre con punto (sin depender de la configuración regional). */
class PayboxDataBuilderTest {

    @Test
    void centsBecomeDollarsWithTwoDecimals() {
        assertThat(PayboxDataBuilder.dollars(2500)).isEqualTo("25.00");
        assertThat(PayboxDataBuilder.dollars(1)).isEqualTo("0.01");
        assertThat(PayboxDataBuilder.dollars(5)).isEqualTo("0.05");
        assertThat(PayboxDataBuilder.dollars(199)).isEqualTo("1.99");
        assertThat(PayboxDataBuilder.dollars(123456)).isEqualTo("1234.56");
    }

    @Test
    void zeroIsWrittenWithTwoDecimals() {
        assertThat(PayboxDataBuilder.dollars(0)).isEqualTo("0.00");
    }

    @Test
    void usesADotWhateverTheDefaultLocale() {
        java.util.Locale previous = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("es-EC"));
        try {
            assertThat(PayboxDataBuilder.dollars(2550)).isEqualTo("25.50");
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }
}
