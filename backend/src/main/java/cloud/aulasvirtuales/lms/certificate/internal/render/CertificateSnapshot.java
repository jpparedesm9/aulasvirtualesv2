package cloud.aulasvirtuales.lms.certificate.internal.render;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Lo que se imprime en un certificado (spec frente C §5.3, §6.2), ya resuelto: los datos que la plantilla apaga llegan nulos.
 * {@code type} es {@code PARTICIPATION} o {@code APPROVAL}; la nota solo se imprime en aprobación. {@code accentColor} es
 * {@code #RRGGBB} (otro valor o nulo usa el acento por defecto). Imágenes en PNG o JPEG; una que no se pueda leer se omite.
 */
public record CertificateSnapshot(String locale, String type, String institutionName, String participantName,
                                  String nationalIdOrNull, String courseName, BigDecimal hoursOrNull, LocalDate startOrNull,
                                  LocalDate endOrNull, Integer gradePercentOrNull, String periodNameOrNull, LocalDate issuedOn,
                                  String code, String verificationUrl, CertificateStyle style, String accentColor,
                                  byte[] logoOrNull, List<Signature> signatures, String footerOrNull) {

    public static final int MAX_SIGNATURES = 3;

    /** Una firma: imagen (PNG o JPEG, puede ser nula), nombre y cargo. */
    public record Signature(byte[] image, String name, String role) { }

    public CertificateSnapshot {
        if (!"PARTICIPATION".equals(type) && !"APPROVAL".equals(type)) {
            throw new IllegalArgumentException("Tipo de certificado desconocido: " + type);
        }
        Objects.requireNonNull(participantName, "participantName");
        Objects.requireNonNull(courseName, "courseName");
        Objects.requireNonNull(issuedOn, "issuedOn");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(verificationUrl, "verificationUrl");
        Objects.requireNonNull(style, "style");
        signatures = signatures == null ? List.of() : List.copyOf(signatures);
        if (signatures.size() > MAX_SIGNATURES) {
            throw new IllegalArgumentException("Como mucho " + MAX_SIGNATURES + " firmas");
        }
    }

    boolean approval() { return "APPROVAL".equals(type); }
}
