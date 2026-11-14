package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.Claim;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Trabajos de fondo de los paquetes SCORM sobre la institución del contexto: procesar los pendientes, de uno en uno, y barrer los que ya
 * no se usan. Cada paquete va en sus propias transacciones: el fallo de uno no impide los demás y reintentar es seguro.
 */
@Component
class ScormJobs {

    private static final Logger log = LoggerFactory.getLogger(ScormJobs.class);

    /** Lo que dura la concesión de un paquete reclamado: pasado ese tiempo (una réplica que murió a mitad) se puede volver a reclamar. */
    static final Duration LEASE = Duration.ofMinutes(30);

    private final PackageStore store;
    private final PackageProcessor processor;
    private final PackageFiles files;
    private final Assets assets;
    private final ScormProperties props;
    private final TransactionTemplate tx;

    ScormJobs(PackageStore store, PackageProcessor processor, PackageFiles files, Assets assets, ScormProperties props,
              PlatformTransactionManager txManager) {
        this.store = store;
        this.processor = processor;
        this.files = files;
        this.assets = assets;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Procesa los paquetes en proceso de uno en uno hasta que no queda ninguno reclamable; devuelve cuántos procesó. Antes da por fallidos
     * (con {@code storage}) los paquetes venenosos y borra lo que hubieran escrito. Cada reclamo usa la hora real ({@link #nextClaim}),
     * no la del comienzo de la pasada: en una pasada larga, un reclamo tardío no nace ya vencido.
     */
    int processPending(Instant passStart) {
        UUID tenant = TenantContext.require();
        for (UUID poisoned : store.failExhausted(later(passStart, Instant.now()), LEASE)) {
            log.error("Paquete SCORM {}: {} reclamos sin terminar; se marca como fallido (storage)", poisoned, PackageStore.MAX_CLAIMS);
            try {
                files.deleteAll(PackageFiles.prefix(tenant, poisoned));
            } catch (RuntimeException e) {
                log.warn("No se pudieron borrar los archivos del paquete SCORM {}: {}", poisoned, e.toString());
            }
        }
        int processed = 0;
        Optional<Claim> next;
        while ((next = nextClaim(passStart)).isPresent()) {
            try {
                processor.process(next.get());
            } catch (RuntimeException e) {
                log.error("Paquete SCORM {}: el proceso falló sin marcar el paquete; se reintentará al vencer la concesión", next.get().packageId(), e);
            }
            processed++;
        }
        return processed;
    }

    /** El siguiente reclamo, con la hora real (nunca anterior al comienzo de la pasada). */
    Optional<Claim> nextClaim(Instant passStart) {
        return store.claimNext(later(passStart, Instant.now()), LEASE);
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    /**
     * Borra los paquetes que no son vigentes ni tienen intentos, pasado {@code app.scorm.sweep-min-age}: primero sus archivos de R2 (si
     * falla, el paquete queda para la próxima pasada), después, en una transacción, la fila (con sus módulos) y el {@code .zip} (fila ya,
     * objeto tras el commit). La fila solo se borra si sigue cumpliendo las condiciones. Devuelve cuántos borró.
     */
    int sweep(Instant now) {
        UUID tenant = TenantContext.require();
        int swept = 0;
        for (PackageRow p : store.sweepable(now.minus(props.sweepMinAge()))) {
            try {
                files.deleteAll(PackageFiles.prefix(tenant, p.id()));
                Boolean deleted = tx.execute(s -> {
                    boolean gone = store.delete(p.id());
                    if (gone && p.assetId() != null) assets.delete(p.assetId());
                    return gone;
                });
                if (Boolean.TRUE.equals(deleted)) swept++;
            } catch (RuntimeException e) {
                log.warn("Barrido del paquete SCORM {} fallido: {}", p.id(), e.toString());
            }
        }
        return swept;
    }
}
