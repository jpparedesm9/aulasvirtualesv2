package cloud.aulasvirtuales.lms.membership.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Candado consultivo DE SESIÓN en una conexión propia, para serializar entre réplicas un trabajo que llama a PayPal sin abrir una
 * transacción (R5). El cuerpo corre fuera de toda transacción y puede abrir las suyas (otra conexión). Se suelta antes de devolver
 * la conexión al pool; si no se puede garantizar, la conexión se descarta. Exige datasource directo o en modo sesión.
 */
@Component
class SessionAdvisoryLock {

    private static final Logger log = LoggerFactory.getLogger(SessionAdvisoryLock.class);
    private final DataSource dataSource;

    SessionAdvisoryLock(DataSource dataSource) { this.dataSource = dataSource; }

    <T> T withLock(String key, Supplier<T> body) {
        Connection c;
        try {
            c = dataSource.getConnection();
        } catch (SQLException e) {
            throw new IllegalStateException("Sin conexión para el candado " + key, e);
        }
        boolean locked = false;
        try {
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_lock(hashtextextended(?, 0))")) {
                ps.setString(1, key);
                ps.execute();
            }
            locked = true;
            return body.get();
        } catch (SQLException e) {
            throw new IllegalStateException("Candado " + key + " no disponible", e);
        } finally {
            release(c, key, locked);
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
