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
 * Candado consultivo DE SESIÓN de Postgres, sin espera, para que una tarea programada corra en una sola réplica a la vez (las dos réplicas
 * de {@code app} ejecutan todos los {@code @Scheduled}). Va en una conexión propia mientras dura el trabajo, así que sirve también cuando
 * el trabajo llama a servicios externos fuera de toda transacción (un candado de transacción no serviría). Si otra réplica lo tiene, no se
 * ejecuta nada y devuelve {@code null}. Se suelta antes de devolver la conexión; si no se puede garantizar, la conexión se descarta. Clave:
 * {@code hashtextextended('<módulo>-<tarea>:' || <institución>, 0)}, como el resto de candados del proyecto. Exige una conexión directa o
 * en modo sesión (no un pooler en modo transacción).
 */
@Component
public class SessionTryLock {
    private static final Logger log = LoggerFactory.getLogger(SessionTryLock.class);

    /**
     * Constant: UNLOCKED
     *
     * Sin candado: ejecuta siempre (pruebas que construyen el planificador a mano).
     */
    public static final SessionTryLock UNLOCKED = new SessionTryLock(null);

    private final DataSource dataSource;

    @Autowired
    public SessionTryLock(DataSource dataSource) { this.dataSource = dataSource; }

    /**
     * Function: withTryLock
     *
     * Ejecuta {@code body} si consigue el candado {@code key}; si no (otra réplica lo tiene, o sin conexión), {@code null} sin ejecutarlo.
     *
     * Parameters:
     *
     *    key  - Clave del candado, con la forma descrita en la clase.
     *    body - Trabajo a ejecutar mientras se tiene el candado.
     *
     * Returns:
     *
     *    Lo que devuelva {@code body}, o null si no se ejecutó (o si {@code body} devuelve null).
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
     * Como {@link #withTryLock(String, Supplier)} para un trabajo sin resultado.
     *
     * Parameters:
     *
     *    key  - Clave del candado.
     *    body - Trabajo a ejecutar.
     *
     * Returns:
     *
     *    true si se ejecutó; false si otra réplica tenía el candado.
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
            else c.abort(Runnable::run);   // la conexión podría seguir con el candado: nunca vuelve al pool
        } catch (SQLException ignored) {
            // nada más que hacer: la conexión ya no se usa
        }
    }
}
