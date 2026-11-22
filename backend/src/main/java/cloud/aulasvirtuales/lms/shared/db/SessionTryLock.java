package cloud.aulasvirtuales.lms.shared.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Class: SessionTryLock
 *
 * Postgres SESSION-level advisory lock, without waiting, so that a scheduled task runs on a single replica at a time (both {@code app}
 * replicas run every {@code @Scheduled}). It sits on its own connection while the work lasts, so it also works when
 * the work calls external services outside any transaction (a transaction lock would not do). If another replica holds it, nothing is
 * run and it returns {@code null}. It is released before returning the connection; if that cannot be guaranteed, the connection is discarded. Key:
 * {@code hashtextextended('<module>-<task>:' || <institution>, 0)}, like the project's other locks. It requires a direct or
 * session-mode connection (not a transaction-mode pooler).
 */
@Component
public class SessionTryLock {
    private static final Logger log = LoggerFactory.getLogger(SessionTryLock.class);

    /**
     * Constant: UNLOCKED
     *
     * No lock: always runs (tests that build the scheduler by hand).
     */
    public static final SessionTryLock UNLOCKED = new SessionTryLock(null);

    private final DataSource dataSource;

    @Autowired
    public SessionTryLock(DataSource dataSource) { this.dataSource = dataSource; }

    /**
     * Function: withTryLock
     *
     * Runs {@code body} if it obtains the lock {@code key}; if not (another replica holds it, or no connection), {@code null} without running it.
     *
     * Parameters:
     *
     *    key  - Lock key, shaped as described in the class.
     *    body - Work to run while holding the lock.
     *
     * Returns:
     *
     *    Whatever {@code body} returns, or null if it did not run (or if {@code body} returns null).
     */
    public <T> T withTryLock(String key, Supplier<T> body) {
        if (dataSource == null) return body.get();
        Connection c;
        try {
            c = dataSource.getConnection();
        } catch (SQLException e) {
            log.info("Sin conexión para el candado {}: {}", key, e.getClass().getName());
            return null;
        }
        boolean locked = false;
        try {
            locked = query(c, "SELECT pg_try_advisory_lock(hashtextextended(?, 0))", key);
            return locked ? body.get() : null;
        } catch (SQLException e) {
            log.info("Candado {} no disponible: {}", key, e.getClass().getName());
            return null;
        } finally {
            release(c, key, locked);
        }
    }

    /**
     * Function: runWithTryLock
     *
     * Like {@link #withTryLock(String, Supplier)} for work without a result.
     *
     * Parameters:
     *
     *    key  - Lock key.
     *    body - Work to run.
     *
     * Returns:
     *
     *    true if it ran; false if another replica held the lock.
     */
    public boolean runWithTryLock(String key, Runnable body) {
        return withTryLock(key, () -> { body.run(); return Boolean.TRUE; }) != null;
    }

    private static boolean query(Connection c, String sql, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static void release(Connection c, String key, boolean locked) {
        boolean clean = true;
        if (locked) {
            try {
                clean = query(c, "SELECT pg_advisory_unlock(hashtextextended(?, 0))", key);
            } catch (SQLException e) {
                clean = false;
            }
        }
        try {
            if (clean) c.close();
            else c.abort(Runnable::run);   // the connection might still hold the lock: it never returns to the pool
        } catch (SQLException ignored) {
            // nothing else to do: the connection is no longer used
        }
    }
}
