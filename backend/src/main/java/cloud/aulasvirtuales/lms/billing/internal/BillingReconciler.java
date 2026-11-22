package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SaleRecovery;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: BillingReconciler
 *
 * Repaso de suscripciones (spec §6.5): vence, avisa, limpia pendientes y concilia con PayPal. Un solo nodo a la vez.
 *
 * El bloqueo asesor global es de SESIÓN y vive en una conexión propia mientras dura el barrido; el barrido no corre dentro de ninguna
 * transacción: cada paso usa las transacciones cortas de {@link SubscriptionService} (bloqueo por suscripción) y las llamadas a PayPal
 * quedan fuera de ellas. Una transacción envolvente haría que todos esos bloqueos y una conexión se sostuvieran hasta el final del
 * barrido. El fallo de una suscripción se registra (solo la clase) y no aborta el resto.
 */
@Component
public class BillingReconciler {
    private static final Logger log = LoggerFactory.getLogger(BillingReconciler.class);
    static final int MAX_PAYPAL_PER_TICK = 200;
    static final Duration PENDING_MAX_AGE = Duration.ofHours(24);
    static final Duration EXPIRING_LEAD = Duration.ofDays(7);
    private static final String LOCK = "hashtextextended('billing:reconcile', 0)";

    private final SubscriptionStore subs;
    private final SubscriptionService service;
    private final BillingSettings settings;
    private final DataSource dataSource;
    private final ObjectProvider<PayPalSubscriptionHandler> handlers;
    private final LateChargeRefunds lateCharges;
    private final TenantLookup tenants;
    private final SaleRecovery sales;

    BillingReconciler(SubscriptionStore subs, SubscriptionService service, BillingSettings settings, DataSource dataSource,
                      ObjectProvider<PayPalSubscriptionHandler> handlers, LateChargeRefunds lateCharges, TenantLookup tenants, SaleRecovery sales) {
        this.subs = subs; this.service = service; this.settings = settings; this.dataSource = dataSource; this.handlers = handlers;
        this.lateCharges = lateCharges; this.tenants = tenants; this.sales = sales;
    }

    /**
     * Function: tick
     *
     * Repaso completo ({@link #sweep}) cada {@code app.billing.reconcile-delay} (6 h por omisión) bajo el candado de sesión global.
     */
    @Scheduled(fixedDelayString = "${app.billing.reconcile-delay:PT6H}", initialDelayString = "${app.billing.reconcile-initial-delay:PT5M}")
    public void tick() { underLock("Repaso de cobros", this::sweep); }

    /**
     * Function: retryCancels
     *
     * Tic rápido (spec §4.1: primer reintento de una baja pendiente en 15 minutos como máximo): reintenta en PayPal las bajas pedidas y
     * aún sin confirmar y los reembolsos de los cobros tardíos (de planes y de membresías: todos son pagos de billing). Bajo el mismo
     * candado de sesión que el repaso: nunca se solapa con él ni con otro nodo. Cada pasada se detiene tras 5 caídas seguidas de PayPal
     * (un rechazo propio de una fila se salta sin contar).
     */
    @Scheduled(fixedDelayString = "${app.billing.cancel-retry-delay:PT10M}", initialDelayString = "${app.billing.cancel-retry-initial-delay:PT2M}")
    public void retryCancels() { underLock("Reintento de bajas", this::retryPendingCancels); }

    /**
     * Function: underLock
     *
     * Ejecuta {@code work} con el candado de sesión global; si otro nodo lo tiene, no hace nada.
     */
    private void underLock(String what, Runnable work) {
        Connection lockConnection;
        try {
            lockConnection = dataSource.getConnection();
        } catch (SQLException e) {
            log.warn("{}: sin conexión para el bloqueo ({})", what, e.getClass().getSimpleName());
            return;
        }
        boolean locked = false;
        try {
            locked = tryLock(lockConnection);
            if (!locked) {
                log.debug("{}: otro nodo tiene el candado", what);
                return;
            }
            work.run();
        } catch (SQLException e) {
            log.warn("{}: bloqueo no disponible ({})", what, e.getClass().getSimpleName());
        } finally {
            release(lockConnection, locked);
        }
    }

    /**
     * Function: retryPendingCancels
     *
     * Planes de institución, membresías (y demás suscripciones ajenas) por el SPI y, después, los cobros tardíos sin reembolsar.
     */
    private void retryPendingCancels() {
        try {
            service.retryPendingCancels();
        } catch (RuntimeException e) {
            log.warn("Reintento de bajas de planes fallido ({})", e.getClass().getSimpleName());
        }
        for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
            try {
                h.retryPendingCancels();
            } catch (RuntimeException e) {
                log.warn("Reintento de bajas de {} fallido ({})", h.getClass().getSimpleName(), e.getClass().getSimpleName());
            }
        }
        try {
            lateCharges.retryPending();
        } catch (RuntimeException e) {
            log.warn("Reembolso de cobros tardíos fallido ({})", e.getClass().getSimpleName());
        }
    }

    private static boolean tryLock(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT pg_try_advisory_lock(" + LOCK + ")")) {
            return rs.next() && rs.getBoolean(1);
        }
    }

    /**
     * Function: release
     *
     * Suelta el bloqueo de sesión antes de devolver la conexión al pool; si no se puede garantizar, la conexión se descarta.
      */
    private static void release(Connection c, boolean locked) {
        boolean clean = true;
        if (locked) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT pg_advisory_unlock(" + LOCK + ")")) {
                clean = rs.next() && rs.getBoolean(1);
            } catch (SQLException e) {
                clean = false;
            }
        }
        try {
            if (!clean) {
                log.warn("Repaso de cobros: el bloqueo no se liberó limpiamente; se descarta la conexión");
                c.abort(Runnable::run);
            } else c.close();
        } catch (SQLException e) {
            log.warn("Repaso de cobros: no se pudo cerrar la conexión del bloqueo ({})", e.getClass().getSimpleName());
        }
    }

    /**
     * Function: sweep
     *
     * El repaso sin el candado (las pruebas lo llaman directamente: {@link #tick} se omite si otro nodo o el tic programado lo tiene). Orden:
     * suscripciones que no son de PayPal (vencer o avisar de que vencen pronto), las de PayPal (hasta {@value #MAX_PAYPAL_PER_TICK} por pasada:
     * relleno de ventas perdidas, abandonar pendientes de más de 24 h, vencer o conciliar) y el barrido de los {@link PayPalSubscriptionHandler}.
     * El fallo de una fila se registra y no aborta el resto.
     */
    void sweep() {
        Instant now = Instant.now();
        Duration grace = Duration.ofDays(settings.graceDays());
        for (Sub s : subs.openNonPayPal()) {
            try {
                sweepNonPayPal(s, now, grace);
            } catch (RuntimeException e) {
                log.warn("Repaso de cobros: suscripción {} no procesada ({})", s.id(), e.getClass().getSimpleName());
            }
        }
        for (Sub s : subs.openPayPal(MAX_PAYPAL_PER_TICK)) {
            try {
                sweepPayPal(s, now, grace);
            } catch (RuntimeException e) {
                log.warn("Repaso de cobros: suscripción {} no conciliada ({})", s.id(), e.getClass().getSimpleName());
            }
        }
        // Membresías y demás suscripciones ajenas (cobros B, R4): bajo el mismo candado de sesión y sin transacción exterior.
        for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
            try {
                h.sweep();
            } catch (RuntimeException e) {
                log.warn("Repaso de cobros: barrido de {} fallido ({})", h.getClass().getSimpleName(), e.getClass().getSimpleName());
            }
        }
    }

    /**
     * Function: sweepNonPayPal
     *
     * Cupón, manual y prepago: vence si le toca; si no, avisa una sola vez cuando falta una semana o menos ({@code EXPIRING_LEAD}).
     */
    private void sweepNonPayPal(Sub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null) return;
        if (SubscriptionService.isDue(s, now, grace)) {
            service.expireIfDue(s, grace);
        } else if (s.expiringNotifiedAt() == null && !s.currentPeriodEnd().isAfter(now.plus(EXPIRING_LEAD))) {
            service.markExpiring(s);
        }
    }

    /**
     * Function: sweepPayPal
     *
     * Una suscripción de PayPal: corta el cobro si la institución está suspendida y no tenía la baja pedida, rellena las ventas perdidas
     * (ADR-0121), y luego abandona la PENDING vieja, vence la que le toca o la concilia con PayPal.
     */
    private void sweepPayPal(Sub s, Instant now, Duration grace) {
        if (s.source() != SubscriptionSource.PAYPAL) return;
        // red de seguridad del oyente de TenantStatusChanged (un evento perdido) y relleno de las ya suspendidas al desplegar: la misma
        // baja con origen TENANT_SUSPENDED; las que ya la tienen pedida siguen el curso normal
        if (s.status().open() && !SubscriptionService.cancelRequested(s) && suspended(s)) {
            service.cancelForSuspension(s.tenantId());
            return;
        }
        // relleno (ADR-0121): antes de decidir si vence, las ventas que PayPal cobró y cuyo webhook no llegó entran como si hubiera
        // llegado (alargan o reabren el periodo); si PayPal falla, la fila no se procesa en esta pasada (no se vence a ciegas)
        if (s.status() != SubscriptionStatus.PENDING && sales.recover(s.paypalSubscriptionId()) > 0) {
            s = subs.byId(s.id()).orElse(s);
            if (!s.status().open()) return;
        }
        if (s.status() == SubscriptionStatus.PENDING && s.createdAt().isBefore(now.minus(PENDING_MAX_AGE))) {
            service.abandonPending(s);
        } else if (SubscriptionService.isDue(s, now, grace)) {
            service.expireIfDue(s, grace);
        } else {
            service.reconcile(s);   // incluye las marcadas para terminar: reintenta su baja en PayPal o cierra la fila
        }
    }

    /**
     * Function: suspended
     *
     * Estado de la institución por la API pública de tenancy (billing → tenancy; nunca al revés).
      */
    private boolean suspended(Sub s) {
        return tenants.byId(s.tenantId()).map(t -> t.status() == TenantStatus.SUSPENDED).orElse(false);
    }
}
