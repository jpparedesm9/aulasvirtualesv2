package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;

/**
 * Enum: CertificateType
 *
 * Tipo de certificado (spec frente C §4.1); el nombre es el valor de {@code certificate.type}.
 */
public enum CertificateType {
    PARTICIPATION, APPROVAL;

    /**
     * Function: parse
     *
     * El tipo que envía un cliente; otro valor o nulo ⇒ 422 {@code VALIDATION}.
     */
    public static CertificateType parse(String value) {
        if (value != null) {
            for (CertificateType t : values()) if (t.name().equals(value)) return t;
        }
        throw new DomainException(ErrorCode.VALIDATION);
    }
}
