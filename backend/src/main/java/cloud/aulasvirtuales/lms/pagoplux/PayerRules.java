package cloud.aulasvirtuales.lms.pagoplux;

import cloud.aulasvirtuales.lms.pagoplux.internal.ParamSanitizer;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.regex.Pattern;

/**
 * Class: PayerRules
 *
 * El único lugar con las reglas de los datos del pagador que el Paybox exige: los usan la creación del pedido de pago y los perfiles de
 * facturación, para que lo que se guarda y lo que viaja al Paybox sea lo mismo. Los errores nombran el campo, nunca su valor.
 */
public final class PayerRules {

    /** Los topes del cuerpo de la petición: el saneador corta donde la validación del cuerpo ya rechaza, nunca antes. */
    public static final int IDENTIFICATION_MAX = 20;
    public static final int NAME_MAX = 100;
    public static final int PHONE_MAX = 20;
    public static final int ADDRESS_MAX = 200;
    public static final int EMAIL_MAX = 254;

    /** Lo mínimo de un correo que sobrevive al saneado: algo antes y algo después de la única arroba, sin espacios. */
    private static final Pattern SANITIZED_EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+");

    private PayerRules() { }

    /**
     * Function: validated
     *
     * La identificación normalizada y el nombre, el teléfono, la dirección y el correo saneados a sus topes. Se valida en este orden:
     * identificación, nombre, dirección, teléfono, correo. El correo no se corrige en silencio: si el saneado lo altera (quitó, colapsó o
     * cortó algo) se rechaza, porque {@code o&brien@x.com} llegaría como {@code obrien@x.com}, quizá otro buzón.
     *
     * Parameters:
     *
     *    raw - Datos tal como llegaron de la petición o del perfil de facturación.
     *
     * Returns:
     *
     *    Los datos normalizados y saneados.
     *
     * Throws:
     *
     *    DomainException - 422 {@code VALIDATION} si la identificación no es una cédula o un RUC válidos, si tras sanearlos el nombre, la
     *    dirección o el teléfono quedan vacíos, o si el correo se queda sin un lado de la arroba o el saneado lo altera. El {@code arg} del
     *    error es el nombre del campo y su propiedad {@code field} es {@code payer.} seguido del campo (p. ej. {@code payer.email}); ningún valor viaja en el error.
     */
    public static PayerData validated(PayerData raw) {
        String identification = EcuadorId.normalize(raw.identification());
        if (!EcuadorId.isValid(identification)) throw invalid("identification", "payer.identification");
        PayerData payer = sanitized(new PayerData(identification, raw.name(), raw.phone(), raw.address(), raw.email()));
        if (payer.name().isEmpty()) throw invalid("payer.name", "payer.name");
        if (payer.address().isEmpty()) throw invalid("payer.address", "payer.address");
        if (payer.phone().isEmpty()) throw invalid("payer.phone", "payer.phone");
        // el nombre, la dirección y el teléfono se sanean en silencio (solo un resultado vacío se rechaza); el correo no: quitarle un carácter
        // puede dejar la dirección de otra persona. Si el saneado cambió algo respecto a lo recibido (sin contar los espacios de los extremos),
        // se rechaza entero. Un correo nulo o en blanco ya falla por la forma
        if (!SANITIZED_EMAIL.matcher(payer.email()).matches() || !payer.email().equals(raw.email().strip())) throw invalid("payer.email", "payer.email");
        return payer;
    }

    /**
     * Function: sanitized
     *
     * El nombre, el teléfono, la dirección y el correo saneados a sus topes ({@link ParamSanitizer}); la identificación pasa tal cual. Es
     * idempotente y no valida nada (un dato puede quedar vacío): es el saneado que aplica {@link #validated} y el que reaplica el Paybox.
     *
     * Parameters:
     *
     *    raw - Datos del pagador.
     *
     * Returns:
     *
     *    Los mismos datos con los textos saneados.
     */
    public static PayerData sanitized(PayerData raw) {
        return new PayerData(raw.identification(), ParamSanitizer.clean(raw.name(), NAME_MAX), ParamSanitizer.clean(raw.phone(), PHONE_MAX),
                ParamSanitizer.clean(raw.address(), ADDRESS_MAX), ParamSanitizer.clean(raw.email(), EMAIL_MAX));
    }

    private static DomainException invalid(String arg, String field) {
        return new DomainException(ErrorCode.VALIDATION, arg).withProperty("field", field);
    }
}
