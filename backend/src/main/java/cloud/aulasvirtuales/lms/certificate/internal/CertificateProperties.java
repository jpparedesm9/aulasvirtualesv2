package cloud.aulasvirtuales.lms.certificate.internal;

import java.time.DateTimeException;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.certificate.*}. {@code zone}: zona horaria de la plataforma en la que se calculan todas las fechas impresas en un certificado
 * (emisión, inicio y fin del curso), igual para todos los participantes e ignorando la zona de su perfil (Ruling 5); no hay zona por
 * institución.
 */
@ConfigurationProperties("app.certificate")
record CertificateProperties(@DefaultValue("America/Guayaquil") String zone) {

    CertificateProperties {
        try {
            ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("app.certificate.zone no es una zona horaria válida: " + zone, e);
        }
    }

    ZoneId zoneId() { return ZoneId.of(zone); }
}
