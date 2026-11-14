package cloud.aulasvirtuales.lms.shared.backup;

import java.time.Instant;
import java.util.UUID;

/**
 * Se publica, en el contexto de la institución restaurada y fuera de toda transacción, cuando una restauración ya escribió sus tablas
 * (y, si el respaldo los traía, sus archivos). Quien guarda en el almacén datos derivados que el respaldo no lleva (p. ej. la versión
 * descomprimida de un paquete SCORM) los vuelve a generar aquí. Un fallo del oyente no deshace la restauración.
 */
public record TenantRestored(UUID tenantId, Instant at) { }
