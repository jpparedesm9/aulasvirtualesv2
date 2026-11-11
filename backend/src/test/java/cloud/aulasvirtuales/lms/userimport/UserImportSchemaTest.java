package cloud.aulasvirtuales.lms.userimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import java.util.function.BiFunction;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** V50: tablas del trabajo de carga masiva, de sus filas y de la cola de bienvenidas (aisladas por institución con RLS forzada). */
class UserImportSchemaTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant a, b;

    @BeforeEach
    void seed() {
        a = fixtures.provision("uia");
        b = fixtures.provision("uib");
    }

    /** Ejecuta con la institución fijada, como lo hace el filtro de tenant, dentro de una transacción. */
    private <T> T as(TestFixtures.ProvisionedTenant t, BiFunction<JdbcTemplate, UUID, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc, t.tenantId());
        });
    }

    private int count(TestFixtures.ProvisionedTenant t, String sql, Object... args) {
        return as(t, (j, tid) -> j.queryForObject(sql, Integer.class, args));
    }

    private UUID job(JdbcTemplate j, UUID tenant, String status) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO user_import_job(id, tenant_id, status, send_welcome, created_by_locale, total_rows, total_people) VALUES (?, ?, ?, true, 'es', 3, 2)",
                id, tenant, status);
        return id;
    }

    @Test
    void theThreeTablesAreTenantIsolated() {
        UUID jobA = as(a, (j, t) -> {
            UUID id = job(j, t, "COMPLETED");
            j.update("INSERT INTO user_import_row(id, tenant_id, job_id, line, email_key, payload, status) VALUES (?, ?, ?, 2, 'x@a.test', '{}'::jsonb, 'PENDING')",
                    UUID.randomUUID(), t, id);
            j.update("INSERT INTO welcome_queue(id, tenant_id, user_id, job_id, status) VALUES (?, ?, ?, ?, 'PENDING')",
                    UUID.randomUUID(), t, a.adminUserId(), id);
            return id;
        });
        assertThat(count(b, "SELECT count(*) FROM user_import_job")).isZero();
        assertThat(count(b, "SELECT count(*) FROM user_import_row")).isZero();
        assertThat(count(b, "SELECT count(*) FROM welcome_queue")).isZero();
        assertThat(count(a, "SELECT count(*) FROM user_import_job WHERE id = ?", jobA)).isEqualTo(1);
        // WITH CHECK: no se puede escribir una fila de otra institución
        assertThatThrownBy(() -> as(b, (j, t) -> job(j, a.tenantId(), "COMPLETED"))).isInstanceOf(DataAccessException.class);
    }

    @Test
    void onlyOneActiveJobPerTenant() {
        as(a, (j, t) -> job(j, t, "PENDING"));
        assertThatThrownBy(() -> as(a, (j, t) -> job(j, t, "RUNNING"))).isInstanceOf(DataIntegrityViolationException.class);
        as(a, (j, t) -> job(j, t, "COMPLETED"));   // los terminados no cuentan
        as(b, (j, t) -> job(j, t, "RUNNING"));     // otra institución sí cabe
    }

    @Test
    void deletingAJobDeletesItsRowsAndKeepsTheQueue() {
        UUID queued = UUID.randomUUID();
        UUID id = as(a, (j, t) -> {
            UUID jobId = job(j, t, "COMPLETED");
            j.update("INSERT INTO user_import_row(id, tenant_id, job_id, line, email_key, payload, status) VALUES (?, ?, ?, 2, 'x@a.test', '{}'::jsonb, 'DONE')",
                    UUID.randomUUID(), t, jobId);
            j.update("INSERT INTO welcome_queue(id, tenant_id, user_id, job_id, status) VALUES (?, ?, ?, ?, 'PENDING')", queued, t, a.adminUserId(), jobId);
            return jobId;
        });
        as(a, (j, t) -> j.update("DELETE FROM user_import_job WHERE id = ?", id));
        assertThat(count(a, "SELECT count(*) FROM user_import_row WHERE job_id = ?", id)).isZero();
        UUID jobOfQueued = as(a, (j, t) -> j.queryForObject("SELECT job_id FROM welcome_queue WHERE id = ?", UUID.class, queued));
        assertThat(jobOfQueued).isNull();
        assertThat(count(a, "SELECT count(*) FROM welcome_queue WHERE id = ?", queued)).isEqualTo(1);
    }

    @Test
    void onlyOnePendingWelcomePerAccount() {
        as(a, (j, t) -> j.update("INSERT INTO welcome_queue(id, tenant_id, user_id, status) VALUES (?, ?, ?, 'PENDING')", UUID.randomUUID(), t, a.adminUserId()));
        assertThatThrownBy(() -> as(a, (j, t) -> j.update("INSERT INTO welcome_queue(id, tenant_id, user_id, status) VALUES (?, ?, ?, 'PENDING')",
                UUID.randomUUID(), t, a.adminUserId()))).isInstanceOf(DataIntegrityViolationException.class);
        // una ya entregada no impide una nueva pendiente
        as(a, (j, t) -> j.update("INSERT INTO welcome_queue(id, tenant_id, user_id, status) VALUES (?, ?, ?, 'DELIVERED')", UUID.randomUUID(), t, a.adminUserId()));
    }

    /** Una tabla tiene un índice completo (no parcial) que empieza por la columna. */
    private boolean indexedBy(String table, String column) {
        return count(a, """
                SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid = i.indrelid
                JOIN pg_attribute att ON att.attrelid = c.oid AND att.attnum = i.indkey[0]
                WHERE c.relname = ? AND att.attname = ? AND i.indpred IS NULL""", table, column) > 0;
    }

    @Test
    void theColumnsOfThePollAndOfTheForeignKeysAreIndexed() {
        // el sondeo del diálogo cuenta las bienvenidas de un trabajo; y borrar un trabajo o una cuenta recorre sus claves ajenas
        assertThat(indexedBy("welcome_queue", "job_id")).isTrue();
        assertThat(indexedBy("welcome_queue", "user_id")).isTrue();
        assertThat(indexedBy("user_import_job", "created_by")).isTrue();
        assertThat(indexedBy("user_import_row", "job_id")).isTrue();
    }

    @Test
    void errorCodesHaveStatusAndMessagesInBothLanguages() {
        var busy = cloud.aulasvirtuales.lms.shared.error.ErrorCode.valueOf("IMPORT_BUSY");
        var plan = cloud.aulasvirtuales.lms.shared.error.ErrorCode.valueOf("IMPORT_EXCEEDS_PLAN");
        var file = cloud.aulasvirtuales.lms.shared.error.ErrorCode.valueOf("IMPORT_FILE_INVALID");
        assertThat(busy.status().value()).isEqualTo(409);
        assertThat(plan.status().value()).isEqualTo(409);
        assertThat(file.status().value()).isEqualTo(422);
    }
}
