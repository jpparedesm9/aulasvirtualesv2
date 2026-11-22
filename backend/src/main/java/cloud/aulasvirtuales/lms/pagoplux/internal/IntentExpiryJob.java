package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.shared.db.SessionTryLock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: IntentExpiryJob
 *
 * Tarea programada de PagoPlux (spec §4.5): caduca los pedidos {@code PENDING} sin aviso pasado su plazo y reintenta las liquidaciones a
 * medias ({@link SettlementService#retryStuck}). Una sola réplica a la vez, con el candado de sesión {@code pagoplux:expire}; si otra lo
 * tiene, no hace nada. Como {@code BillingReconciler}, el bean existe siempre y el {@code @Scheduled} solo corre con
 * {@code app.scheduling.enabled} (que condiciona {@code SchedulingConfig}); las pruebas llaman a {@link #run()}. No es transaccional: cada
 * paso usa las transacciones cortas del almacén y la liquidación abre las suyas. El fallo de un paso se registra (solo la clase) y no
 * impide el otro.
 */
@Component
public class IntentExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(IntentExpiryJob.class);

    static final String LOCK_KEY = "pagoplux:expire";

    private final SessionTryLock lock;
    private final PaymentIntentStore intents;
    private final SettlementService settlement;

    IntentExpiryJob(SessionTryLock lock, PaymentIntentStore intents, SettlementService settlement) {
        this.lock = lock;
        this.intents = intents;
        this.settlement = settlement;
    }

    /**
     * Function: run
     *
     * Una pasada: caduca los pedidos vencidos y reintenta las liquidaciones a medias. Corre cada {@code app.pagoplux.expiry-delay}
     * (por omisión 5 minutos) y no hace nada si otra réplica tiene el candado.
     */
    @Scheduled(fixedDelayString = "${app.pagoplux.expiry-delay:PT5M}")
    public void run() {
        boolean ran = lock.runWithTryLock(LOCK_KEY, () -> {
            try {
                int expired = intents.expireOlderThan(Instant.now());
                if (expired > 0) log.info("Pedidos PagoPlux caducados: {}", expired);
            } catch (RuntimeException e) {
                log.warn("Caducidad de pedidos PagoPlux fallida ({})", e.getClass().getSimpleName());
            }
            try {
                settlement.retryStuck();
            } catch (RuntimeException e) {
                log.warn("Reintento de liquidaciones PagoPlux fallido ({})", e.getClass().getSimpleName());
            }
        });
        if (!ran) log.debug("Tarea de PagoPlux: otra réplica tiene el candado");
    }
}
