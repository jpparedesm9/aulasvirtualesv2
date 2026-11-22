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
 * Candado consultivo DE SESIÓN en una conexión propia, para serializar entre réplicas un trabajo que llama a PayPal sin abrir una
 * transacción (R5). El cuerpo corre fuera de toda transacción y puede abrir las suyas (otra conexión). Quien espera NO retiene una
 * conexión del pool: intenta {@code pg_try_advisory_lock}, y si no lo obtiene devuelve la conexión, duerme y reintenta hasta
 * {@link #MAX_WAIT_MILLIS}; vencido el plazo lanza {@code BILLING_STATE} (409, reintentable). El candado se suelta antes de devolver
 * la conexión al pool; si no se puede garantizar, la conexión se descarta. Exige datasource directo o en modo sesión.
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
     * Corre el cuerpo con el candado de sesión de la clave, fuera de toda transacción. Si otra réplica lo tiene, reintenta sin retener una
     * conexión del pool hasta {@link #MAX_WAIT_MILLIS}.
     *
     * Parameters:
     *
     *    key  - Clave del candado, p. ej. {@code membership:plan:} más el id de la institución.
     *    body - Trabajo a ejecutar con el candado.
     *
     * Returns:
     *
     *    Lo que devuelva el cuerpo.
     *
     * Throws:
     *
     *    DomainException - {@code BILLING_STATE} (409, reintentable) si vence el plazo sin obtener el candado.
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
