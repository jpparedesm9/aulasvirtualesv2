package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.PayerData;
import cloud.aulasvirtuales.lms.pagoplux.PayerRules;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Scripts;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Los datos que el navegador pasa a {@code Data.init} del Paybox de PagoPlux (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4)
 * y los scripts que debe cargar: las claves son exactamente las de la guía del Paybox, con los importes en dólares y dos decimales.
 * Los datos personales del pagador viajan solo en esta respuesta: no se guardan. Los datos libres que no son una cifra fija (nombre,
 * dirección, teléfono y correo del pagador, y el nombre del establecimiento) salen saneados ({@link ParamSanitizer}): sin
 * {@code & = { } < >} ni caracteres de control, como la descripción.
 */
final class PayboxDataBuilder {

    static final String JQUERY = "https://code.jquery.com/jquery-3.4.1.min.js";
    static final String PAYBOX_SANDBOX = "https://sandbox-paybox.pagoplux.com/paybox/index_angular.js";
    static final String PAYBOX_PRODUCTION = "https://paybox.pagoplux.com/paybox/index_angular.js";

    /** Los topes de {@code PagoPluxDtos.PayerBody}, que viven en {@link PayerRules}: el saneador corta donde la validación del cuerpo ya rechaza. */
    static final int NAME_MAX = PayerRules.NAME_MAX;
    static final int PHONE_MAX = PayerRules.PHONE_MAX;
    static final int ADDRESS_MAX = PayerRules.ADDRESS_MAX;
    static final int EMAIL_MAX = PayerRules.EMAIL_MAX;
    /** El tope del ajuste del nombre del establecimiento (el validador de {@code SettingRegistry}, que además le exige una letra o un dígito). */
    static final int ESTABLISHMENT_NAME_MAX = 80;

    private PayboxDataBuilder() { }

    /**
     * El pagador con su nombre, dirección, teléfono y correo saneados a los topes de {@code PayerBody}: delega en
     * {@link PayerRules#sanitized}, el mismo saneado con el que se validó el pedido, para que lo que se valida y lo que viaja al Paybox sea lo
     * mismo. Es idempotente; no valida nada (un dato puede quedar vacío).
     */
    static Payer sanitize(Payer payer) {
        PayerData clean = PayerRules.sanitized(new PayerData(payer.identification(), payer.name(), payer.phone(), payer.address(), payer.email()));
        return new Payer(clean.identification(), clean.name(), clean.phone(), clean.address(), clean.email());
    }

    /**
     * {@code identification} ya normalizada ({@link cloud.aulasvirtuales.lms.pagoplux.EcuadorId#normalize}); {@code description} ya saneada ({@link DescriptionSanitizer}). El
     * pagador se sanea aquí ({@link #sanitize}) y el nombre del establecimiento, a su tope; el correo del establecimiento no: su validador
     * solo admite {@code [A-Za-z0-9._%+-]} y {@code @}.
     */
    static Map<String, Object> data(PagoPluxConfig config, Payer payer, String identification, AmountSplitter.Split split, String description) {
        Payer clean = sanitize(payer);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("PayboxRemail", config.establishmentEmail());
        data.put("PayboxSendmail", clean.email());
        data.put("PayboxRename", ParamSanitizer.clean(config.establishmentName(), ESTABLISHMENT_NAME_MAX));
        data.put("PayboxSendname", clean.name());
        data.put("PayboxBase0", dollars(split.base0Cents()));
        data.put("PayboxBase12", dollars(split.base12Cents()));
        data.put("PayboxDescription", description);
        data.put("PayboxProduction", config.prod());
        data.put("PayboxEnvironment", environment(config));
        data.put("PayboxLanguage", "es");
        data.put("PayboxPagoPlux", true);
        data.put("PayboxDirection", clean.address());
        data.put("PayBoxClientPhone", clean.phone());
        data.put("PayBoxClientIdentification", identification);
        data.put("PayboxRecurrent", false);
        return data;
    }

    static String environment(PagoPluxConfig config) { return config.prod() ? "prod" : "sandbox"; }

    static Scripts scripts(PagoPluxConfig config) { return new Scripts(JQUERY, config.prod() ? PAYBOX_PRODUCTION : PAYBOX_SANDBOX); }

    /** Dólares con dos decimales y punto a partir de centavos, sin pasar por coma flotante ni por la configuración regional. */
    static String dollars(int cents) { return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100); }
}
