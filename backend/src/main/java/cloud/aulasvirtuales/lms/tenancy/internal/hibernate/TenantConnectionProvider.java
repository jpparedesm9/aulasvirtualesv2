package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.engine.jdbc.connections.spi.MultiTenantConnectionProvider;
import org.springframework.stereotype.Component;

/**
 * Class: TenantConnectionProvider
 *
 * Isolation between institutions in the database: when handing out a connection for an institution it sets the session variable
 * {@code app.tenant_id}, which PostgreSQL's row-level security (RLS) policies compare with the {@code tenant_id} column. When
 * it is returned it clears it; if it cannot be cleared, the connection is evicted from the pool so that it never carries the previous institution into another
 * request. "any" connections (without an institution) set nothing. It works together with {@code RlsRoleGuard}, which prevents starting with a role that
 * bypasses RLS.
 */
@Component
public class TenantConnectionProvider implements MultiTenantConnectionProvider<UUID> {

    private static final String SET = "SELECT set_config('app.tenant_id', ?, false)";
    private final DataSource dataSource;

    public TenantConnectionProvider(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Connection getAnyConnection() throws SQLException {
        return dataSource.getConnection();
    }

    @Override
    public void releaseAnyConnection(Connection connection) throws SQLException {
        connection.close();
    }

    @Override
    public Connection getConnection(UUID tenantId) throws SQLException {
        Connection c = dataSource.getConnection();
        try (PreparedStatement ps = c.prepareStatement(SET)) {
            ps.setString(1, tenantId.toString());
            ps.execute();
        } catch (SQLException e) {
            c.close();
            throw e;
        }
        return c;
    }

    @Override
    public void releaseConnection(UUID tenantId, Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SET)) {
            ps.setString(1, "");
            ps.execute();
        } catch (SQLException | RuntimeException e) {
            // If the reset fails the connection might keep another tenant's app.tenant_id: it never returns to the pool.
            discard(connection, e);
            throw e;
        }
        connection.close();
    }

    private void discard(Connection connection, Exception cause) {
        try {
            HikariDataSource hikari = dataSource instanceof HikariDataSource h ? h
                    : dataSource.isWrapperFor(HikariDataSource.class) ? dataSource.unwrap(HikariDataSource.class)
                    : null;
            if (hikari != null) {
                hikari.evictConnection(connection);
            } else {
                connection.abort(Runnable::run);
            }
        } catch (SQLException | RuntimeException suppressed) {
            cause.addSuppressed(suppressed);
        }
    }

    @Override
    public boolean supportsAggressiveRelease() {
        return false;
    }

    @Override
    public boolean isUnwrappableAs(Class<?> unwrapType) {
        return false;
    }

    @Override
    public <T> T unwrap(Class<T> unwrapType) {
        throw new UnsupportedOperationException();
    }
}
