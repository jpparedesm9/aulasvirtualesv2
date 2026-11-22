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
 * PagoPlux scheduled task (spec §4.5): expires {@code PENDING} orders without a notice past their deadline and retries half-done
 * settlements ({@link SettlementService#retryStuck}). One replica at a time, with the session lock {@code pagoplux:expire}; if another
 * holds it, it does nothing. Like {@code BillingReconciler}, the bean always exists and the {@code @Scheduled} only runs with
 * {@code app.scheduling.enabled} (which conditions {@code SchedulingConfig}); tests call {@link #run()}. It is not transactional: each step
 * uses the store's short transactions and the settlement opens its own. The failure of one step is logged (class only) and does not prevent
 * the other.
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
     * One pass: expires the overdue orders and retries half-done settlements. It runs every {@code app.pagoplux.expiry-delay} (5 minutes by
     * default) and does nothing if another replica holds the lock.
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
