package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Tope técnico de un único PUT de material de curso. Los límites de negocio (por archivo y por institución) los aplica `material`. */
@ConfigurationProperties("app.storage.material")
public record MaterialUploadProperties(@DefaultValue("1073741824") long maxUploadBytes) { }
