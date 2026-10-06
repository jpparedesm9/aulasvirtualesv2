package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class TenantConnectionProviderTest {

    private final UUID tenant = UUID.randomUUID();
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement ps = mock(PreparedStatement.class);

    private void stubStatement() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(ps);
    }

    @Test
    void acquireSetsTenantId() throws SQLException {
        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenReturn(connection);
        stubStatement();

        Connection c = new TenantConnectionProvider(ds).getConnection(tenant);

        org.assertj.core.api.Assertions.assertThat(c).isSameAs(connection);
        verify(ps).setString(1, tenant.toString());
        verify(ps).execute();
        verify(connection, never()).close();
    }

    @Test
    void normalReleaseResetsTenantIdAndClosesConnection() throws SQLException {
        DataSource ds = mock(DataSource.class);
        stubStatement();

        new TenantConnectionProvider(ds).releaseConnection(tenant, connection);

        InOrder order = inOrder(ps, connection);
        order.verify(ps).setString(1, "");
        order.verify(ps).execute();
        order.verify(connection).close();
        verify(connection, never()).abort(any());
    }

    @Test
    void resetFailureAbortsConnectionInsteadOfReturningItToThePool() throws SQLException {
        DataSource ds = mock(DataSource.class);
        stubStatement();
        doThrow(new SQLException("boom")).when(ps).execute();

        assertThatThrownBy(() -> new TenantConnectionProvider(ds).releaseConnection(tenant, connection))
                .isInstanceOf(SQLException.class).hasMessage("boom");

        verify(connection).abort(any());
        verify(connection, never()).close();
    }

    @Test
    void resetFailureEvictsConnectionFromHikariPool() throws SQLException {
        HikariDataSource ds = mock(HikariDataSource.class);
        stubStatement();
        doThrow(new SQLException("boom")).when(ps).execute();

        assertThatThrownBy(() -> new TenantConnectionProvider(ds).releaseConnection(tenant, connection))
                .isInstanceOf(SQLException.class).hasMessage("boom");

        verify(ds).evictConnection(eq(connection));
        verify(connection, never()).close();
        verify(connection, never()).abort(any());
    }
}
