package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.PayerData;
import cloud.aulasvirtuales.lms.pagoplux.PayerRules;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Scripts;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Class: PayboxDataBuilder
 *
 * The data the browser passes to the PagoPlux Paybox's {@code Data.init} (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4)
 * and the scripts it must load: the keys are exactly those of the Paybox guide, with amounts in dollars and two decimals. The payer's
 * personal data travels only in this response: it is not stored. Free-form data that is not a fixed figure (the payer's name, address,
 * phone and email, and the establishment name) goes out sanitized ({@link ParamSanitizer}): without {@code & = { } < >} or control
 * characters, like the description.
 */
final class PayboxDataBuilder {

    static final String JQUERY = "https://code.jquery.com/jquery-3.4.1.min.js";
    static final String PAYBOX_SANDBOX = "https://sandbox-paybox.pagoplux.com/paybox/index_angular.js";
    static final String PAYBOX_PRODUCTION = "https://paybox.pagoplux.com/paybox/index_angular.js";

    /** The caps of {@code PagoPluxDtos.PayerBody}, which live in {@link PayerRules}: the sanitizer cuts where the body validation already rejects. */
    static final int NAME_MAX = PayerRules.NAME_MAX;
    static final int PHONE_MAX = PayerRules.PHONE_MAX;
    static final int ADDRESS_MAX = PayerRules.ADDRESS_MAX;
    static final int EMAIL_MAX = PayerRules.EMAIL_MAX;
    /** The cap of the establishment name setting (the {@code SettingRegistry} validator, which also requires a letter or a digit). */
    static final int ESTABLISHMENT_NAME_MAX = 80;

    private PayboxDataBuilder() { }

    /**
     * Function: sanitize
     *
     * The payer with their name, address, phone and email sanitized to the caps of {@code PayerBody}: it delegates to
     * {@link PayerRules#sanitized}, the same sanitizing with which the order was validated, so that what is validated and what travels to
     * the Paybox are the same. It is idempotent; it validates nothing (a datum can end up empty).
     *
     * Parameters:
     *
     *    payer - Payer as stored or received by the order.
     *
     * Returns:
     *
     *    The sanitized payer.
     */
    static Payer sanitize(Payer payer) {
        PayerData clean = PayerRules.sanitized(new PayerData(payer.identification(), payer.name(), payer.phone(), payer.address(), payer.email()));
        return new Payer(clean.identification(), clean.name(), clean.phone(), clean.address(), clean.email());
    }

    /**
     * Function: data
     *
     * Builds the map for {@code Data.init} with the exact keys of the Paybox guide. The payer is sanitized here ({@link #sanitize}) and the
     * establishment name, to its cap; the establishment email is not: its validator only admits {@code [A-Za-z0-9._%+-]} and {@code @}.
     *
     * Parameters:
     *
     *    config         - PagoPlux configuration (establishment and environment).
     *    payer          - Payer; sanitized here.
     *    identification - Already normalized ({@link cloud.aulasvirtuales.lms.pagoplux.EcuadorId#normalize}).
     *    split          - Breakdown of the amount by base ({@link AmountSplitter}).
     *    description    - Already sanitized ({@link DescriptionSanitizer}).
     *
     * Returns:
     *
     *    The data in insertion order, with amounts in dollars and two decimals.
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

    /**
     * Function: dollars
     *
     * Dollars with two decimals and a period from cents, without going through floating point or the locale.
     *
     * Parameters:
     *
     *    cents - Amount in cents.
     *
     * Returns:
     *
     *    Text like {@code 12.05}.
     */
    static String dollars(int cents) { return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100); }
}
