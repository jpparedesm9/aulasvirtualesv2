package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Class: RlsRoleGuard
 *
 * Fails startup if the application's runtime role is a superuser or has BYPASSRLS: in that case the RLS
 * policies are not applied and isolation between tenants is silently disabled.
 */
@Component
public class RlsRoleGuard implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RlsRoleGuard.class);
    private static final String QUERY =
            "SELECT current_user, (rolsuper OR rolbypassrls) FROM pg_roles WHERE rolname = current_user";

    private final DataSource dataSource;
    private final boolean enabled;

    public RlsRoleGuard(DataSource dataSource, @Value("${app.tenancy.rls-guard:true}") boolean enabled) {
        this.dataSource = dataSource;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) throws SQLException {
        if (!enabled) {
            log.warn("RLS role guard disabled (app.tenancy.rls-guard=false): tenant isolation is not verified");
            return;
        }
        check(dataSource);
    }

    /**
     * Function: check
     *
     * Parameters:
     *
     *    ds - Data source to check.
     *
     * Throws:
     *
     *    IllegalStateException if the role with which {@code ds} opens a connection bypasses RLS (superuser or BYPASSRLS) or its
     *    privileges cannot be read.
     */
    static void check(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(QUERY)) {
            if (!rs.next()) throw new IllegalStateException("Cannot determine the runtime DB role privileges");
            if (rs.getBoolean(2)) {
                throw new IllegalStateException("Runtime DB role '" + rs.getString(1)
                        + "' is superuser or bypasses RLS; tenant isolation would be disabled");
            }
        }
    }
}
