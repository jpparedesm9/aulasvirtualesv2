package cloud.aulasvirtuales.lms.userimport.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pasos de una misma persona intercalados: lo que cambia entre la revalidación (paso 1) y la cuenta o las asignaciones (pasos 2 y 3).
 * Se para el procesamiento justo después de revalidar con un gancho del paquete ({@link UserImportJobs#afterRevalidation}).
 */
class UserImportJobsInterleavingTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired UserImportJobs jobs;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String mat;

    @BeforeEach
    void seed() {
        t = fixtures.provision("intercala");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT101\",\"fullName\":\"Matemáticas\"}");
        assertThat(r).hasStatus(201);
        mat = TenantApi.json(r, "$.id");
    }

    @AfterEach
    void unhook() {
        jobs.afterRevalidation(() -> { });
    }

    private <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    private long count(String query, Object... args) {
        return sql(jdbc -> jdbc.queryForObject(query, Long.class, args));
    }

    private String launched(String csv) {
        var r = api.postCsv(admin, "/api/tenant/user-imports?sendWelcome=true", csv);
        assertThat(r).hasStatus(202);
        return TenantApi.json(r, "$.id");
    }

    private Map<String, Object> job(String id) {
        return TenantApi.json(api.get(admin, "/api/tenant/user-imports/" + id), "$");
    }

    @Test
    void twoPassesOverTheSamePersonCreateOneAccountAndApplyItsRows() throws Exception {
        String id = launched("correo,nombre,curso\nana@nueva.test,Ana,MAT101\nana@nueva.test,Ana,\n");
        // las dos pasadas revalidan a Ana antes de que ninguna llegue a su cuenta
        CyclicBarrier bothRevalidated = new CyclicBarrier(2);
        jobs.afterRevalidation(() -> {
            try {
                bothRevalidated.await(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> passes = List.of(pool.submit(() -> TenantContext.runAs(t.tenantId(), () -> jobs.process())),
                    pool.submit(() -> TenantContext.runAs(t.tenantId(), () -> jobs.process())));
            for (Future<Integer> pass : passes) pass.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT count(*) FROM app_user WHERE email = 'ana@nueva.test'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM welcome_queue WHERE job_id = ?::uuid", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM user_import_row WHERE job_id = ?::uuid AND status = 'DONE' AND outcome = 'CREATED'", id)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid", mat)).isEqualTo(1);
        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("processedPeople", 1).containsEntry("createdCount", 1)
                .containsEntry("existingCount", 0).containsEntry("errorRows", 0);
    }

    @Test
    void anExistingPersonIsCountedOnceUnderTwoPasses() throws Exception {
        api.createUser(admin, "beto");
        String id = launched("correo,nombre,curso\nbeto@%s.test,Beto,MAT101\n".formatted(t.slug()));
        CyclicBarrier bothRevalidated = new CyclicBarrier(2);
        jobs.afterRevalidation(() -> {
            try {
                bothRevalidated.await(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> passes = List.of(pool.submit(() -> TenantContext.runAs(t.tenantId(), () -> jobs.process())),
                    pool.submit(() -> TenantContext.runAs(t.tenantId(), () -> jobs.process())));
            for (Future<Integer> pass : passes) pass.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("processedPeople", 1).containsEntry("existingCount", 1)
                .containsEntry("errorRows", 0);
        assertThat(count("SELECT count(*) FROM user_import_row WHERE job_id = ?::uuid AND status = 'DONE' AND outcome = 'EXISTING'", id)).isEqualTo(1);
    }

    @Test
    void aSectionDeletedAfterRevalidationIsReportedAsSuchNotAsAMissingCourse() {
        var g = api.post(admin, "/api/tenant/courses/" + mat + "/groups", "{\"name\":\"A\"}");
        assertThat(g).hasStatus(201);
        String group = TenantApi.json(g, "$.id");
        String id = launched("correo,nombre,curso,paralelo\nana@nueva.test,Ana,MAT101,A\n");
        // el paralelo desaparece entre la revalidación y la matrícula
        jobs.afterRevalidation(() -> sql(jdbc -> jdbc.update("DELETE FROM course_group WHERE id = ?::uuid", group)));

        TenantContext.runAs(t.tenantId(), () -> jobs.process());

        String reason = sql(jdbc -> jdbc.queryForObject("SELECT reason FROM user_import_row WHERE job_id = ?::uuid", String.class, id));
        assertThat(reason).isEqualTo(RowValidator.GROUP_NOT_FOUND);
        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 1).containsEntry("errorRows", 1);
    }
}
