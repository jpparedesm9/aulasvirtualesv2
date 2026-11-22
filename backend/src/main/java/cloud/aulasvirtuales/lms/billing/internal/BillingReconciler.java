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
 * Subscription sweep (spec §6.5): expires, warns, cleans up pending ones and reconciles with PayPal. One node at a time.
 *
 * The global advisory lock is a SESSION lock and lives on its own connection for the duration of the sweep; the sweep does not run inside
 * any transaction: each step uses the short transactions of {@link SubscriptionService} (per-subscription lock) and the PayPal calls stay
 * outside them. A wrapping transaction would make all those locks and one connection be held until the end of the sweep. The failure of one
 * subscription is logged (class only) and does not abort the rest.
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
     * Full sweep ({@link #sweep}) every {@code app.billing.reconcile-delay} (6 h by default) under the global session lock.
     */
    @Scheduled(fixedDelayString = "${app.billing.reconcile-delay:PT6H}", initialDelayString = "${app.billing.reconcile-initial-delay:PT5M}")
    public void tick() { underLock("Repaso de cobros", this::sweep); }

    /**
     * Function: retryCancels
     *
     * Fast tick (spec §4.1: first retry of a pending cancellation within 15 minutes at most): retries in PayPal the requested and still
     * unconfirmed cancellations and the refunds of late charges (of plans and of memberships: they are all billing payments). Under the
     * same session lock as the sweep: it never overlaps with it or with another node. Each pass stops after 5 consecutive PayPal outages (a
     * rejection specific to one row is skipped without counting).
     */
    @Scheduled(fixedDelayString = "${app.billing.cancel-retry-delay:PT10M}", initialDelayString = "${app.billing.cancel-retry-initial-delay:PT2M}")
    public void retryCancels() { underLock("Reintento de bajas", this::retryPendingCancels); }

    /**
     * Function: underLock
     *
     * Runs {@code work} with the global session lock; if another node holds it, it does nothing.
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
     * Institution plans, memberships (and other third-party subscriptions) through the SPI and, afterwards, the late charges not yet
     * refunded.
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
     * Releases the session lock before returning the connection to the pool; if that cannot be guaranteed, the connection is discarded.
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
     * The sweep without the lock (tests call it directly: {@link #tick} is skipped if another node or the scheduled tick holds it). Order:
     * non-PayPal subscriptions (expire or warn that they expire soon), PayPal ones (up to {@value #MAX_PAYPAL_PER_TICK} per pass: backfill
     * of lost sales, abandon pending ones older than 24 h, expire or reconcile) and the sweep of the {@link PayPalSubscriptionHandler}s.
     * The failure of one row is logged and does not abort the rest.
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
        // Memberships and other third-party subscriptions (B charges, R4): under the same session lock and without an outer transaction.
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
     * Coupon, manual and prepaid: expires if it is due; otherwise warns only once when a week or less remains ({@code EXPIRING_LEAD}).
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
     * A PayPal subscription: cuts off the charge if the institution is suspended and had not requested the cancellation, backfills lost
     * sales (ADR-0121), and then abandons the old PENDING one, expires the one that is due or reconciles it with PayPal.
     */
    private void sweepPayPal(Sub s, Instant now, Duration grace) {
        if (s.source() != SubscriptionSource.PAYPAL) return;
        // safety net for the TenantStatusChanged listener (a lost event) and backfill of those already suspended on deploy: the same
        // cancellation with origin TENANT_SUSPENDED; those that already have it requested follow the normal course
        if (s.status().open() && !SubscriptionService.cancelRequested(s) && suspended(s)) {
            service.cancelForSuspension(s.tenantId());
            return;
        }
        // backfill (ADR-0121): before deciding whether it expires, the sales that PayPal charged and whose webhook did not arrive enter as
        // if it had arrived (they extend or reopen the period); if PayPal fails, the row is not processed in this pass (it is not expired
        // blindly)
        if (s.status() != SubscriptionStatus.PENDING && sales.recover(s.paypalSubscriptionId()) > 0) {
            s = subs.byId(s.id()).orElse(s);
            if (!s.status().open()) return;
        }
        if (s.status() == SubscriptionStatus.PENDING && s.createdAt().isBefore(now.minus(PENDING_MAX_AGE))) {
            service.abandonPending(s);
        } else if (SubscriptionService.isDue(s, now, grace)) {
            service.expireIfDue(s, grace);
        } else {
            service.reconcile(s);   // includes those marked to end: retries its cancellation in PayPal or closes the row
        }
    }

    /**
     * Function: suspended
     *
     * Institution status through the public tenancy API (billing → tenancy; never the other way around).
     */
    private boolean suspended(Sub s) {
        return tenants.byId(s.tenantId()).map(t -> t.status() == TenantStatus.SUSPENDED).orElse(false);
    }
}
