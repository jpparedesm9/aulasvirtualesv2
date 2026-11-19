package cloud.aulasvirtuales.lms.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Auditoría de rendimiento del backend, punto 5 (contrapresión): cuando el pool no entrega una conexión dentro de
 * {@code spring.datasource.hikari.connection-timeout}, o la base no responde, la petición recibe un 503 {@code SERVICE_BUSY} con
 * {@code Retry-After} en vez de un 500, y el registro lleva una línea sin traza (bajo saturación llegan cientos iguales).
 */
@ExtendWith(OutputCaptureExtension.class)
class ProblemAdviceServiceBusyTest {

    private static final String POOL_TIMEOUT = "HikariPool-1 - Connection is not available, request timed out after 10000ms";

    private final ProblemAdvice advice = new ProblemAdvice(new Messages(new StaticMessageSource()));

    @Test
    void aTransactionThatCouldNotGetAConnectionInTimeIs503WithRetryAfter() {
        ResponseEntity<ProblemDetail> r = advice.handleDatabaseUnavailable(
                new CannotCreateTransactionException("Could not open JPA EntityManager for transaction", new SQLTransientConnectionException(POOL_TIMEOUT)));
        assertThat(r.getStatusCode().value()).isEqualTo(503);
        assertThat(r.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        assertThat(r.getBody().getProperties()).containsEntry("code", "SERVICE_BUSY");
        assertThat(r.getBody().getType()).hasToString("https://aulasvirtuales.cloud/problems/service-busy");
    }

    @Test
    void jdbcAndHibernateFlavoursOfTheSameFailureAreAlso503() {
        assertThat(advice.handleDatabaseUnavailable(new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection",
                new SQLTransientConnectionException(POOL_TIMEOUT))).getStatusCode().value()).isEqualTo(503);
        assertThat(advice.handleDatabaseUnavailable(new DataAccessResourceFailureException("Unable to acquire JDBC Connection"))
                .getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void theLogHasOneLineWithTheCauseAndNoStackTrace(CapturedOutput output) {
        advice.handleDatabaseUnavailable(
                new CannotCreateTransactionException("Could not open JPA EntityManager for transaction", new SQLTransientConnectionException(POOL_TIMEOUT)));
        assertThat(output.getAll()).contains("SQLTransientConnectionException").contains("request timed out after 10000ms")
                .doesNotContain("\tat ").doesNotContain("Unhandled exception");
    }
}
