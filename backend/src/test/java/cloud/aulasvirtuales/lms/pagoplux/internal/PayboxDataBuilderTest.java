package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Datos del Paybox: importes en dólares con dos decimales a partir de centavos, siempre con punto (sin depender de la configuración
 * regional), y datos del pagador saneados antes de salir hacia el navegador.
 */
class PayboxDataBuilderTest {

    private static final PagoPluxConfig CONFIG = new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, 30, "BASE0");
    private static final AmountSplitter.Split SPLIT = new AmountSplitter.Split(2500, 0);
    private static final String EMOJI = "😀";

    private static Map<String, Object> data(Payer payer) { return PayboxDataBuilder.data(CONFIG, payer, "1710034065", SPLIT, "Plan"); }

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

    @Test
    void payerNameAddressPhoneEmailAreSanitizedBeforeTheyReachThePaybox() {
        Map<String, Object> d = data(new Payer("1710034065", "  Ana=María <script>  ", "099 {{7*7}}\n123", "Av. Amazonas & Colón\r\nN12-34", "a&b=c@x.test"));

        assertThat(d).containsEntry("PayboxSendname", "AnaMaría script")
                .containsEntry("PayBoxClientPhone", "099 7*7 123")
                .containsEntry("PayboxDirection", "Av. Amazonas Colón N12-34")
                .containsEntry("PayboxSendmail", "abc@x.test");
        for (String key : new String[] {"PayboxSendname", "PayBoxClientPhone", "PayboxDirection", "PayboxSendmail"}) {
            assertThat((String) d.get(key)).as(key).doesNotContainPattern("[&=<>{}\\p{Cntrl}]");
        }
    }

    @Test
    void cleanPayerDataTravelsUnchanged() {
        Map<String, Object> d = data(new Payer("1710034065", "Juan Pérez", "0991234567", "Calle 1 y Av. 10 de Agosto, Quito", "juan.perez@x.test"));

        assertThat(d).containsEntry("PayboxSendname", "Juan Pérez").containsEntry("PayBoxClientPhone", "0991234567")
                .containsEntry("PayboxDirection", "Calle 1 y Av. 10 de Agosto, Quito").containsEntry("PayboxSendmail", "juan.perez@x.test")
                .containsEntry("PayBoxClientIdentification", "1710034065").containsEntry("PayboxDescription", "Plan");
    }

    @Test
    void payerFieldsAreCutAtTheirLimitsWithoutSplittingAnEmoji() {
        // un emoji que cruza el límite se descarta entero; uno que cabe se conserva
        Map<String, Object> cut = data(new Payer("1710034065", "n".repeat(99) + EMOJI, "9".repeat(19) + EMOJI, "d".repeat(199) + EMOJI, "e".repeat(253) + EMOJI));

        assertThat(cut).containsEntry("PayboxSendname", "n".repeat(99)).containsEntry("PayBoxClientPhone", "9".repeat(19))
                .containsEntry("PayboxDirection", "d".repeat(199)).containsEntry("PayboxSendmail", "e".repeat(253));

        Map<String, Object> fits = data(new Payer("1710034065", "n".repeat(98) + EMOJI, "9".repeat(18) + EMOJI, "d".repeat(198) + EMOJI, "e".repeat(252) + EMOJI));

        assertThat(fits).containsEntry("PayboxSendname", "n".repeat(98) + EMOJI).containsEntry("PayBoxClientPhone", "9".repeat(18) + EMOJI)
                .containsEntry("PayboxDirection", "d".repeat(198) + EMOJI).containsEntry("PayboxSendmail", "e".repeat(252) + EMOJI);

        // y un valor desmesurado no pasa de los topes de PayerBody
        Map<String, Object> oversized = data(new Payer("1710034065", "n".repeat(500), "9".repeat(500), "d".repeat(500), "e".repeat(500)));

        assertThat((String) oversized.get("PayboxSendname")).hasSize(100);
        assertThat((String) oversized.get("PayBoxClientPhone")).hasSize(20);
        assertThat((String) oversized.get("PayboxDirection")).hasSize(200);
        assertThat((String) oversized.get("PayboxSendmail")).hasSize(254);
    }
}
