package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: SessionAdvisoryLock
 *
 * SESSION advisory lock on its own connection, to serialize across replicas a job that calls PayPal without opening a transaction (R5). The
 * body runs outside any transaction and can open its own (another connection). Whoever waits does NOT hold a pool connection: it tries
 * {@code pg_try_advisory_lock}, and if it does not obtain it, it returns the connection, sleeps and retries up to {@link #MAX_WAIT_MILLIS};
 * once the deadline passes it throws {@code BILLING_STATE} (409, retryable). The lock is released before returning the connection to the
 * pool; if that cannot be guaranteed, the connection is discarded. Requires a direct or session-mode datasource.
 */
@Component
class SessionAdvisoryLock {

    static final long MAX_WAIT_MILLIS = 20_000;
    private static final Logger log = LoggerFactory.getLogger(SessionAdvisoryLock.class);
    private final DataSource dataSource;

    SessionAdvisoryLock(DataSource dataSource) { this.dataSource = dataSource; }

    /**
     * Function: withLock
     *
     * Runs the body with the key's session lock, outside any transaction. If another replica holds it, it retries without holding a pool
     * connection up to {@link #MAX_WAIT_MILLIS}.
     *
     * Parameters:
     *
     *    key  - Lock key, e.g. {@code membership:plan:} plus the institution id.
     *    body - Work to run with the lock.
     *
     * Returns:
     *
     *    Whatever the body returns.
     *
     * Throws:
     *
     *    DomainException - {@code BILLING_STATE} (409, retryable) if the deadline passes without obtaining the lock.
     */
    <T> T withLock(String key, Supplier<T> body) {
        long deadline = System.nanoTime() + MAX_WAIT_MILLIS * 1_000_000L;
        while (true) {
            Connection c;
            try {
                c = dataSource.getConnection();
            } catch (SQLException e) {
                throw new IllegalStateException("Sin conexión para el candado " + key, e);
            }
            boolean locked = false;
            try {
                locked = tryLock(c, key);
                if (locked) return body.get();
            } catch (SQLException e) {
                throw new IllegalStateException("Candado " + key + " no disponible", e);
            } finally {
                release(c, key, locked);
            }
            if (System.nanoTime() >= deadline) throw new DomainException(ErrorCode.BILLING_STATE);
            try {
                Thread.sleep(100 + ThreadLocalRandom.current().nextLong(100));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrumpido esperando el candado " + key, e);
            }
        }
    }

    private static boolean tryLock(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_try_advisory_lock(hashtextextended(?, 0))")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static void release(Connection c, String key, boolean locked) {
        boolean clean = true;
        if (locked) {
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    clean = rs.next() && rs.getBoolean(1);
                }
            } catch (SQLException e) {
                clean = false;
            }
        }
        try {
            if (clean) c.close();
            else {
                log.warn("El candado de sesión no se liberó limpiamente; se descarta la conexión");
                c.abort(Runnable::run);
            }
        } catch (SQLException e) {
            log.warn("No se pudo cerrar la conexión del candado ({})", e.getClass().getSimpleName());
        }
    }
}
