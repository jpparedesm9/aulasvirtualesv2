package cloud.aulasvirtuales.lms.backup.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code async=false} ejecuta los trabajos en el hilo de la petición (tests). {@code tempDir} es solo el espacio de trabajo
 * efímero del respaldo: el archivo definitivo se guarda siempre en S3 y el temporal se borra al terminar.
 */
@ConfigurationProperties("app.backup")
public record BackupProperties(@DefaultValue("true") boolean async,
                               @DefaultValue("2147483648") long maxArchiveBytes,
                               @DefaultValue("") String tempDir,
                               @DefaultValue("PT5M") java.time.Duration schedulerDelay,
                               @DefaultValue("PT2H") java.time.Duration staleAfter) { }
