package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserStatusChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Suspender una cuenta corta el cobro de su membresía de PayPal (spec §4.4). {@link UserStatusChanged} llega tras el commit de quien
 * suspendió, con los recursos de esa transacción terminada todavía ligados al hilo: el trabajo corre con la transacción suspendida
 * (NOT_SUPPORTED) para que las escrituras cortas de {@link MemberSubscriptionService} abran las suyas y PayPal se llame fuera de
 * toda transacción. Levantar la suspensión no hace nada. Un fallo se registra y no deshace la suspensión: el repaso de membresías lo
 * repara.
 */
@Component
class MembershipSuspensionListener {

    private static final Logger log = LoggerFactory.getLogger(MembershipSuspensionListener.class);

    private final MemberSubscriptionService subscriptions;
    private final TransactionTemplate outsideTx;

    MembershipSuspensionListener(MemberSubscriptionService subscriptions, PlatformTransactionManager txManager) {
        this.subscriptions = subscriptions;
        this.outsideTx = new TransactionTemplate(txManager);
        this.outsideTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    @EventListener
    void onUserStatusChanged(UserStatusChanged e) {
        if (e.to() != UserAccount.UserStatusView.SUSPENDED) return;
        try {
            outsideTx.executeWithoutResult(st -> subscriptions.cancelForSuspendedUser(e.tenantId(), e.userId()));
        } catch (RuntimeException ex) {
            log.warn("Cuenta {} suspendida: no se cortó el cobro de su membresía, lo repara el repaso ({})", e.userId(), ex.getClass().getSimpleName());
        }
    }
}
