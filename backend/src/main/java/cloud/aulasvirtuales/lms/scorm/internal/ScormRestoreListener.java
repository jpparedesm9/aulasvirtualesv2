package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.shared.backup.TenantRestored;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Tras restaurar una institución, la versión descomprimida de sus paquetes no existe en el almacén (no viaja en el respaldo): cada
 * paquete con {@code .zip} vuelve a {@code PROCESSING} y el trabajo de fondo lo descomprime en el prefijo de la institución, o lo deja
 * {@code UNAVAILABLE} si el respaldo no traía archivos. Un fallo aquí se registra y no deshace la restauración.
 */
@Component
class ScormRestoreListener {
    private static final Logger log = LoggerFactory.getLogger(ScormRestoreListener.class);

    private final PackageStore store;

    ScormRestoreListener(PackageStore store) {
        this.store = store;
    }

    @EventListener
    void onRestored(TenantRestored event) {
        try {
            int requeued = TenantContext.runAs(event.tenantId(), () -> store.requeueAll());
            if (requeued > 0) log.info("Restauración del tenant {}: {} paquetes SCORM vuelven a procesarse", event.tenantId(), requeued);
        } catch (RuntimeException e) {
            log.error("Restauración del tenant {}: no se pudieron reencolar los paquetes SCORM", event.tenantId(), e);
        }
    }
}
