package cloud.aulasvirtuales.lms.pagoplux;

import cloud.aulasvirtuales.lms.pagoplux.internal.ParamSanitizer;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.regex.Pattern;

/**
 * Class: PayerRules
 *
 * The only place with the rules for the payer data that the Paybox requires: they are used by the creation of the payment order and by the
 * billing profiles, so that what is stored and what travels to the Paybox are the same. Errors name the field, never its value.
 */
public final class PayerRules {

    /** The caps of the request body: the sanitizer cuts where the body validation already rejects, never earlier. */
    public static final int IDENTIFICATION_MAX = 20;
    public static final int NAME_MAX = 100;
    public static final int PHONE_MAX = 20;
    public static final int ADDRESS_MAX = 200;
    public static final int EMAIL_MAX = 254;

    /** The minimum of an email that survives sanitizing: something before and something after the single at-sign, without spaces. */
    private static final Pattern SANITIZED_EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+");

    private PayerRules() { }

    /**
     * Function: validated
     *
     * The normalized identification and the name, phone, address and email sanitized to their caps. Validation is in this order:
     * identification, name, address, phone, email. The email is not silently corrected: if the sanitizing alters it (it removed, collapsed
     * or cut something) it is rejected, because {@code o&brien@x.com} would arrive as {@code obrien@x.com}, perhaps another mailbox.
     *
     * Parameters:
     *
     *    raw - Data as it arrived from the request or the billing profile.
     *
     * Returns:
     *
     *    The normalized and sanitized data.
     *
     * Throws:
     *
     *    DomainException - 422 {@code VALIDATION} if the identification is not a valid cédula or RUC, if after sanitizing the name, address
     *    or phone are empty, or if the email is left without one side of the at-sign or the sanitizing alters it. The error's {@code arg}
     *    is the field name and its {@code field} property is {@code payer.} followed by the field (e.g. {@code payer.email}); no value
     *    travels in the error.
     */
    public static PayerData validated(PayerData raw) {
        String identification = EcuadorId.normalize(raw.identification());
        if (!EcuadorId.isValid(identification)) throw invalid("identification", "payer.identification");
        PayerData payer = sanitized(new PayerData(identification, raw.name(), raw.phone(), raw.address(), raw.email()));
        if (payer.name().isEmpty()) throw invalid("payer.name", "payer.name");
        if (payer.address().isEmpty()) throw invalid("payer.address", "payer.address");
        if (payer.phone().isEmpty()) throw invalid("payer.phone", "payer.phone");
        // the name, address and phone are sanitized silently (only an empty result is rejected); the email is not: removing a character
        // could leave another person's address. If the sanitizing changed anything with respect to what was received (not counting leading
        // and trailing spaces), it is rejected entirely. A null or blank email already fails on form
        if (!SANITIZED_EMAIL.matcher(payer.email()).matches() || !payer.email().equals(raw.email().strip())) throw invalid("payer.email", "payer.email");
        return payer;
    }

    /**
     * Function: sanitized
     *
     * The name, phone, address and email sanitized to their caps ({@link ParamSanitizer}); the identification passes as is. It is
     * idempotent and validates nothing (a datum can end up empty): it is the sanitizing that {@link #validated} applies and that the Paybox
     * reapplies.
     *
     * Parameters:
     *
     *    raw - Payer data.
     *
     * Returns:
     *
     *    The same data with the texts sanitized.
     */
    public static PayerData sanitized(PayerData raw) {
        return new PayerData(raw.identification(), ParamSanitizer.clean(raw.name(), NAME_MAX), ParamSanitizer.clean(raw.phone(), PHONE_MAX),
                ParamSanitizer.clean(raw.address(), ADDRESS_MAX), ParamSanitizer.clean(raw.email(), EMAIL_MAX));
    }

    private static DomainException invalid(String arg, String field) {
        return new DomainException(ErrorCode.VALIDATION, arg).withProperty("field", field);
    }
}
