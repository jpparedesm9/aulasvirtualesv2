package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;

/**
 * Enum: CertificateType
 *
 * Certificate type (spec front C §4.1); the name is the value of {@code certificate.type}.
 */
public enum CertificateType {
    PARTICIPATION, APPROVAL;

    /**
     * Function: parse
     *
     * The type a client sends; any other value or null ⇒ 422 {@code VALIDATION}.
     */
    public static CertificateType parse(String value) {
        if (value != null) {
            for (CertificateType t : values()) if (t.name().equals(value)) return t;
        }
        throw new DomainException(ErrorCode.VALIDATION);
    }
}
