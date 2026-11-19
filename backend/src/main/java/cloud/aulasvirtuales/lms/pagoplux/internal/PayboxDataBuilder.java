package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Scripts;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Los datos que el navegador pasa a {@code Data.init} del Paybox de PagoPlux (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4)
 * y los scripts que debe cargar: las claves son exactamente las de la guía del Paybox, con los importes en dólares y dos decimales.
 * Los datos personales del pagador viajan solo en esta respuesta: no se guardan. Los datos libres del pagador (nombre, dirección,
 * teléfono y correo) salen saneados ({@link ParamSanitizer}): sin {@code & = { } < >} ni caracteres de control, como la descripción.
 */
final class PayboxDataBuilder {

    static final String JQUERY = "https://code.jquery.com/jquery-3.4.1.min.js";
    static final String PAYBOX_SANDBOX = "https://sandbox-paybox.pagoplux.com/paybox/index_angular.js";
    static final String PAYBOX_PRODUCTION = "https://paybox.pagoplux.com/paybox/index_angular.js";

    /** Los topes de {@code PagoPluxDtos.PayerBody}: el saneador corta donde la validación del cuerpo ya rechaza, nunca antes. */
    static final int NAME_MAX = 100;
    static final int PHONE_MAX = 20;
    static final int ADDRESS_MAX = 200;
    static final int EMAIL_MAX = 254;

    private PayboxDataBuilder() { }

    /**
     * {@code identification} ya normalizada ({@link EcuadorId#normalize}); {@code description} ya saneada ({@link DescriptionSanitizer}). El
     * nombre, la dirección, el teléfono y el correo del pagador se sanean aquí, a los topes de {@code PayerBody}.
     */
    static Map<String, Object> data(PagoPluxConfig config, Payer payer, String identification, AmountSplitter.Split split, String description) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("PayboxRemail", config.establishmentEmail());
        data.put("PayboxSendmail", ParamSanitizer.clean(payer.email(), EMAIL_MAX));
        data.put("PayboxRename", config.establishmentName());
        data.put("PayboxSendname", ParamSanitizer.clean(payer.name(), NAME_MAX));
        data.put("PayboxBase0", dollars(split.base0Cents()));
        data.put("PayboxBase12", dollars(split.base12Cents()));
        data.put("PayboxDescription", description);
        data.put("PayboxProduction", config.prod());
        data.put("PayboxEnvironment", environment(config));
        data.put("PayboxLanguage", "es");
        data.put("PayboxPagoPlux", true);
        data.put("PayboxDirection", ParamSanitizer.clean(payer.address(), ADDRESS_MAX));
        data.put("PayBoxClientPhone", ParamSanitizer.clean(payer.phone(), PHONE_MAX));
        data.put("PayBoxClientIdentification", identification);
        data.put("PayboxRecurrent", false);
        return data;
    }

    static String environment(PagoPluxConfig config) { return config.prod() ? "prod" : "sandbox"; }

    static Scripts scripts(PagoPluxConfig config) { return new Scripts(JQUERY, config.prod() ? PAYBOX_PRODUCTION : PAYBOX_SANDBOX); }

    /** Dólares con dos decimales y punto a partir de centavos, sin pasar por coma flotante ni por la configuración regional. */
    static String dollars(int cents) { return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100); }
}
