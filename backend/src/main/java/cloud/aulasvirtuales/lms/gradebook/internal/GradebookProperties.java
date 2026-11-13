package cloud.aulasvirtuales.lms.gradebook.internal;

import java.time.DateTimeException;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Zona horaria de la plataforma ({@code app.certificate.zone}, la misma que usan los certificados; no hay zona por institución): decide
 * a qué día pertenece una fecha de entrega al colocar las tareas en los bloques. Se enlaza aquí para no depender del módulo certificate.
 */
@ConfigurationProperties("app.certificate")
record GradebookProperties(@DefaultValue("America/Guayaquil") String zone) {

    GradebookProperties {
        try {
            ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("app.certificate.zone no es una zona horaria válida: " + zone, e);
        }
    }

    ZoneId zoneId() { return ZoneId.of(zone); }
}
