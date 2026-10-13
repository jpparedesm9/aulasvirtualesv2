package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Tope de un archivo de entrega de tarea (25 MiB por defecto); el efectivo nunca supera el tope técnico de un PUT. */
@ConfigurationProperties("app.storage.assignment")
public record AssignmentUploadProperties(@DefaultValue("26214400") long maxUploadBytes) { }
