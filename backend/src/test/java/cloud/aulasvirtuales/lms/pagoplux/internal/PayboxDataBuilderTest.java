package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.PayerBody;
import jakarta.validation.constraints.Size;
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

    private static final Payer CLEAN_PAYER = new Payer("1710034065", "Juan Pérez", "0991234567", "Calle 1", "juan@x.test");

    /** Los datos con un establecimiento de ese nombre (el resto de la configuración, igual que {@link #CONFIG}). */
    private static Map<String, Object> dataForEstablishment(String name) {
        PagoPluxConfig config = new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", name, "cliente", "secreto-1234", 400, 30, "BASE0");
        return PayboxDataBuilder.data(config, CLEAN_PAYER, "1710034065", SPLIT, "Plan");
    }

    /** El {@code @Size.max} que {@code PayerBody} declara para ese componente. */
    private static int dtoLimit(String component) throws NoSuchFieldException {
        return PayerBody.class.getDeclaredField(component).getAnnotation(Size.class).max();
    }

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
    void invisibleFormatCharactersNeverReachThePaybox() {
        // un carácter de ancho cero o direccional pasaría por un nombre «limpio»: se quita en todos los datos libres, también en el establecimiento
        Map<String, Object> d = data(new Payer("1710034065", "Ana\u200bPérez", "099\u200e1234567", "\u202eCalle 1", "\ufeffana@x.test"));

        assertThat(d).containsEntry("PayboxSendname", "AnaPérez").containsEntry("PayBoxClientPhone", "0991234567")
                .containsEntry("PayboxDirection", "Calle 1").containsEntry("PayboxSendmail", "ana@x.test");
        assertThat(dataForEstablishment("Aulas\u200b de\u202e prueba")).containsEntry("PayboxRename", "Aulas de prueba");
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

    @Test
    void establishmentNameIsSanitizedBeforeItReachesThePaybox() {
        // los nombres comerciales suelen llevar & y el validador de ajustes lo admite (solo pide, además de la longitud, una letra o un dígito)
        assertThat(dataForEstablishment("Ríos & Asociados")).containsEntry("PayboxRename", "Ríos Asociados");
        assertThat(dataForEstablishment("A=B {x}")).containsEntry("PayboxRename", "AB x");
        assertThat(dataForEstablishment("<b>Aulas</b>\n  Ecuador")).containsEntry("PayboxRename", "bAulas/b Ecuador");
        // lo limpio viaja igual, con el tope de 80 del ajuste; el correo del establecimiento no se toca (su validador ya lo restringe)
        assertThat(dataForEstablishment("Aulas de prueba")).containsEntry("PayboxRename", "Aulas de prueba").containsEntry("PayboxRemail", "cobros@aulas.example");
        assertThat((String) dataForEstablishment("e".repeat(200)).get("PayboxRename")).hasSize(80);
        assertThat((String) dataForEstablishment("e".repeat(79) + EMOJI).get("PayboxRename")).isEqualTo("e".repeat(79));
    }

    @Test
    void payerCapsMatchTheDtoLimits() throws NoSuchFieldException {
        // el saneador corta donde PayerBody ya rechaza: si alguien cambia un @Size sin cambiar la constante (o al revés), esto avisa
        assertThat(PayboxDataBuilder.NAME_MAX).isEqualTo(dtoLimit("name"));
        assertThat(PayboxDataBuilder.ADDRESS_MAX).isEqualTo(dtoLimit("address"));
        assertThat(PayboxDataBuilder.PHONE_MAX).isEqualTo(dtoLimit("phone"));
        assertThat(PayboxDataBuilder.EMAIL_MAX).isEqualTo(dtoLimit("email"));
    }
}
