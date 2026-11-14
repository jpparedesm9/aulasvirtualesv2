package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.material.ItemDeleting;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Al borrar un ítem SCORM (por la ruta del ítem, de su unidad o de su curso: las tres pasan por el material), en {@link ItemDeleting},
 * antes de la cascada: se borra el {@code .zip} de cada paquete (fila ya, objeto tras el commit) y, <b>tras el commit</b>, sus archivos de
 * R2. La cascada del ítem quita la actividad, los paquetes, los módulos, los intentos y el seguimiento. Si la transacción se deshace, el
 * almacén no se toca.
 */
@Component
class ScormItemCleanup {
    private static final Logger log = LoggerFactory.getLogger(ScormItemCleanup.class);

    private final PackageStore store;
    private final PackageFiles files;
    private final Assets assets;

    ScormItemCleanup(PackageStore store, PackageFiles files, Assets assets) {
        this.store = store;
        this.files = files;
        this.assets = assets;
    }

    @EventListener
    void onItemDeleting(ItemDeleting event) {
        if (event.kind() != ItemKind.SCORM) return;
        UUID tenant = TenantContext.require();
        List<PackageRow> packages = store.ofItem(event.itemId());
        for (PackageRow p : packages) if (p.assetId() != null) assets.delete(p.assetId());
        List<String> prefixes = packages.stream().map(p -> PackageFiles.prefix(tenant, p.id())).toList();
        afterCommit(() -> prefixes.forEach(this::deleteFilesQuietly));
    }

    private void deleteFilesQuietly(String prefix) {
        try {
            files.deleteAll(prefix);
        } catch (RuntimeException e) {
            log.warn("No se pudieron borrar los archivos SCORM de {}: {}", prefix, e.toString());
        }
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }
}
