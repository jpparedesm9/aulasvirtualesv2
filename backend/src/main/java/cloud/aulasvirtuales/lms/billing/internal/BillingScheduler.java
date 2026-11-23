package cloud.aulasvirtuales.lms.billing.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: BillingScheduler
 *
 * Periodic triggers of billing: the full sweep, the fast retry of cancellations and the daily search for lost refunds. The work lives in
 * {@link BillingReconciler} and {@link LostRefundRecovery}, which always exist (tests and other code call them directly); only this bean
 * depends on {@code app.scheduling.enabled}.
 *
 * The triggers must not sit on a bean that always exists: Spring's scheduling can be switched on by something other than
 * {@code SchedulingConfig} (spring-modulith-moments brings its own {@code @EnableScheduling}), and then {@code app.scheduling.enabled=false}
 * would not stop them. That happened in the {@code platform} profile and in every test context, where the background passes raced with the
 * tests that call the same jobs.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class BillingScheduler {

    private final BillingReconciler reconciler;
    private final LostRefundRecovery lostRefunds;

    BillingScheduler(BillingReconciler reconciler, LostRefundRecovery lostRefunds) {
        this.reconciler = reconciler;
        this.lostRefunds = lostRefunds;
    }

    /**
     * Function: sweep
     *
     * Full sweep every {@code app.billing.reconcile-delay} (6 h by default): {@link BillingReconciler#tick}.
     */
    @Scheduled(fixedDelayString = "${app.billing.reconcile-delay:PT6H}", initialDelayString = "${app.billing.reconcile-initial-delay:PT5M}")
    void sweep() { reconciler.tick(); }

    /**
     * Function: retryCancels
     *
     * Fast tick every {@code app.billing.cancel-retry-delay} (10 minutes by default): {@link BillingReconciler#retryCancels}.
     */
    @Scheduled(fixedDelayString = "${app.billing.cancel-retry-delay:PT10M}", initialDelayString = "${app.billing.cancel-retry-initial-delay:PT2M}")
    void retryCancels() { reconciler.retryCancels(); }

    /**
     * Function: recoverLostRefunds
     *
     * Daily pass every {@code app.billing.lost-refunds-delay} (24 h by default): {@link LostRefundRecovery#tick}.
     */
    @Scheduled(fixedDelayString = "${app.billing.lost-refunds-delay:PT24H}", initialDelayString = "${app.billing.lost-refunds-initial-delay:PT30M}")
    void recoverLostRefunds() { lostRefunds.tick(); }
}
