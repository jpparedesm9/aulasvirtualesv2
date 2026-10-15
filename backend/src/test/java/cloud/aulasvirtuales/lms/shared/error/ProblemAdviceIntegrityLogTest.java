package cloud.aulasvirtuales.lms.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ProblemDetail;

/**
 * F2: una violación de integridad nunca deja en el registro el detalle de PostgreSQL («Failing row contains (…)»), que copia la fila
 * entera (en {@code withdrawal}, la pista y el destino cifrado). Solo el nombre de la restricción y el SQLState.
 */
@ExtendWith(OutputCaptureExtension.class)
class ProblemAdviceIntegrityLogTest {

    private final ProblemAdvice advice = new ProblemAdvice(new Messages(new StaticMessageSource()));

    @Test
    void integrityViolationsLogOnlyTheConstraintAndTheSqlState(CapturedOutput output) {
        String secret = "pagos-secretos@instituto.test";
        PSQLException pg = new PSQLException(new ServerErrorMessage("SERROR\0VERROR\0C23514\0Mnew row for relation \"withdrawal\" violates check "
                + "constraint \"withdrawal_destination_hint_check\"\0DFailing row contains (" + secret + ", \\x0102)\0twithdrawal\0"
                + "nwithdrawal_destination_hint_check\0"));
        assertThat(pg.getMessage()).contains("Failing row contains");   // la causa sí lo lleva: el manejador no debe copiarlo
        ProblemDetail pd = advice.handleIntegrity(new DataIntegrityViolationException(
                "PreparedStatementCallback; SQL [INSERT INTO withdrawal ...]; " + pg.getMessage(), pg));
        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(output.getAll()).contains("withdrawal_destination_hint_check").contains("23514")
                .doesNotContain("Failing row contains").doesNotContain(secret).doesNotContain("INSERT INTO");
    }

    @Test
    void withoutADriverCauseOnlyTheExceptionTypeIsLogged(CapturedOutput output) {
        advice.handleIntegrity(new DataIntegrityViolationException("Failing row contains (dato)"));
        assertThat(output.getAll()).contains("DataIntegrityViolationException").doesNotContain("Failing row contains").doesNotContain("dato");
    }
}
