package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.TenantStatusChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Suspender una institución cancela en el acto el cobro de su plan (spec §4.5). {@link TenantStatusChanged} llega tras el commit de
 * quien suspendió, con los recursos de esa transacción terminada todavía ligados al hilo: el trabajo corre con la transacción
 * suspendida (NOT_SUPPORTED) para que las escrituras cortas de {@link SubscriptionService} abran las suyas y PayPal se llame fuera de
 * toda transacción. Reactivar la institución no hace nada: el cobro no se reanuda solo. Un fallo se registra y no deshace la
 * suspensión: el tic de reintento de bajas confirma lo que quede pendiente y, si la baja ni siquiera se registró (evento perdido o
 * institución ya suspendida al desplegar), la registra el repaso ({@code BillingReconciler}).
 */
@Component("billingTenantSuspensionListener")
class TenantSuspensionListener {

    private static final Logger log = LoggerFactory.getLogger(TenantSuspensionListener.class);

    private final SubscriptionService subscriptions;
    private final TransactionTemplate outsideTx;

    TenantSuspensionListener(SubscriptionService subscriptions, PlatformTransactionManager txManager) {
        this.subscriptions = subscriptions;
        this.outsideTx = new TransactionTemplate(txManager);
        this.outsideTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    @EventListener
    void onTenantStatusChanged(TenantStatusChanged e) {
        if (e.to() != TenantStatus.SUSPENDED) return;
        try {
            outsideTx.executeWithoutResult(st -> subscriptions.cancelForSuspension(e.tenantId()));
        } catch (RuntimeException ex) {
            log.warn("Institución {} suspendida: no se cortó el cobro de su plan ({})", e.tenantId(), ex.getClass().getSimpleName());
        }
    }
}
