package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class RlsRoleGuardTest extends AbstractIntegrationTest {

    @Autowired DataSource appDataSource;
    @Value("${spring.flyway.url}") String migrationUrl;
    @Value("${spring.flyway.user}") String migrationUser;
    @Value("${spring.flyway.password}") String migrationPassword;

    @Test
    void runtimeRoleIsAcceptedByTheGuard() {
        assertThatCode(() -> RlsRoleGuard.check(appDataSource)).doesNotThrowAnyException();
    }

    @Test
    void superuserRoleIsRejectedByTheGuard() {
        DataSource superuser = new DriverManagerDataSource(migrationUrl, migrationUser, migrationPassword);
        assertThatThrownBy(() -> RlsRoleGuard.check(superuser))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Runtime DB role '" + migrationUser + "' is superuser or bypasses RLS");
    }
}
