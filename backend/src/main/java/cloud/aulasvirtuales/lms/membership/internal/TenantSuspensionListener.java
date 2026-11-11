package cloud.aulasvirtuales.lms.membership.internal;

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
 * Suspender una institución registra en el acto la baja de las membresías de sus miembros (spec §4.5), sin llamar a PayPal: una sola
 * sentencia las marca y el tic de reintento de bajas las pide a PayPal (500 por pasada). {@link TenantStatusChanged} llega tras el
 * commit de quien suspendió, con los recursos de esa transacción terminada todavía ligados al hilo: el trabajo corre con la
 * transacción suspendida (NOT_SUPPORTED) para que abra las suyas. Reactivar la institución no hace nada. Un fallo se registra y no
 * deshace la suspensión: el repaso de membresías registra la misma baja fila a fila.
 */
@Component("membershipTenantSuspensionListener")
class TenantSuspensionListener {

    private static final Logger log = LoggerFactory.getLogger(TenantSuspensionListener.class);

    private final MemberSubscriptionService subscriptions;
    private final TransactionTemplate outsideTx;

    TenantSuspensionListener(MemberSubscriptionService subscriptions, PlatformTransactionManager txManager) {
        this.subscriptions = subscriptions;
        this.outsideTx = new TransactionTemplate(txManager);
        this.outsideTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    @EventListener
    void onTenantStatusChanged(TenantStatusChanged e) {
        if (e.to() != TenantStatus.SUSPENDED) return;
        try {
            outsideTx.executeWithoutResult(st -> subscriptions.cancelForSuspendedTenant(e.tenantId()));
        } catch (RuntimeException ex) {
            log.warn("Institución {} suspendida: no se registró la baja de sus membresías, lo repara el repaso ({})", e.tenantId(),
                    ex.getClass().getSimpleName());
        }
    }
}
