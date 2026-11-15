package cloud.aulasvirtuales.lms.backup.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.backup.internal.domain.BackupJob;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Year;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Un respaldo programado con archivos que no caben en el tope ({@code app.backup.max-archive-bytes}) no deja a la institución sin
 * respaldo: se guarda solo con los datos, queda constancia y se avisa a quienes gestionan los respaldos. El manual sigue fallando.
 */
@Import(BackupFlowTest.MemoryStorage.class)          // mismo contexto de Spring que BackupFlowTest (otro agotaría las conexiones)
class ScheduledBackupFallbackTest extends AbstractIntegrationTest {

    private static final String NOTICE = "backup.files-skipped";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired Assets assets;
    @Autowired BackupEngine engine;
    @Autowired BackupService backups;
    @Autowired DataSource dataSource;
    @Autowired Environment env;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    BackupProperties original;

    @BeforeEach
    void seed() {
        t = fixtures.provision("bakf");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        original = (BackupProperties) ReflectionTestUtils.getField(engine, "props");
    }

    @AfterEach
    void restoreCap() { ReflectionTestUtils.setField(engine, "props", original); }

    /** Se reutiliza el contexto de Spring: el tope se baja solo durante la prueba. */
    private void capAt(long bytes) {
        ReflectionTestUtils.setField(engine, "props",
                new BackupProperties(original.async(), bytes, original.tempDir(), original.schedulerDelay(), original.staleAfter()));
    }

    private void uploadFile(int size) {
        UUID owner = t.adminUserId();
        var ticket = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("informe.pdf", "application/pdf", size, UploadRequest.Visibility.PRIVATE), owner));
        storage.put("t/" + t.tenantId() + "/prv/" + Year.now() + "/" + ticket.assetId(), "application/pdf", new byte[size]);
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));
    }

    private String scheduledBackup(boolean files) {
        return TenantContext.runAs(t.tenantId(), () -> backups.startBackup(files, BackupJob.Trigger.SCHEDULED, null)).getId().toString();
    }

    /** Usuario con un rol a medida que solo concede {@code backup:manage} en la raíz de la institución. */
    private UUID customBackupManager() {
        UUID id = UUID.fromString(api.createUser(admin, "custodio"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            UUID role = UUID.randomUUID();
            jdbc.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'custodio_respaldos', 'Custodio')", role, t.tenantId());
            jdbc.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, 'backup:manage', id, 1 FROM scope_node WHERE level = 10", t.tenantId(), role);
            jdbc.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, id FROM scope_node WHERE level = 10", t.tenantId(), id, role);
        });
        return id;
    }

    private long notices(String extraWhere) {
        String sql = "SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + NOTICE + "'" + extraWhere;
        try (Connection c = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); Statement st = c.createStatement(); var rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void scheduledBackupOverTheCapIsSavedWithoutFilesAndWarnsTheBackupManagers() {
        uploadFile(11);
        UUID custodian = customBackupManager();
        UUID student = UUID.fromString(api.createUser(admin, "estudiante"));
        capAt(10);

        String id = scheduledBackup(true);

        var job = api.get(admin, "/api/tenant/backups/" + id);
        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(job).bodyJson().extractingPath("$.error").isNull();
        assertThat(job).bodyJson().extractingPath("$.includeFiles").isEqualTo(false);     // la fila no dice «con archivos»
        assertThat(job).bodyJson().extractingPath("$.stats.files").isEqualTo(0);
        assertThat(job).bodyJson().extractingPath("$.stats.filesSkipped.reason").isEqualTo("too-large");
        assertThat(job).bodyJson().extractingPath("$.stats.filesSkipped.totalBytes").isEqualTo(11);
        assertThat(job).bodyJson().extractingPath("$.stats.filesSkipped.limitBytes").isEqualTo(10);
        assertThat(job).bodyJson().extractingPath("$.stats.course").isNotNull();             // los datos sí están
        assertThat(storage.exists("t/" + t.tenantId() + "/prv/backups/" + id + ".zip")).isTrue();

        assertThat(notices("")).isEqualTo(2);
        assertThat(notices(" AND user_id = '" + t.adminUserId() + "' AND link = '/admin/backups'")).isEqualTo(1);
        assertThat(notices(" AND user_id = '" + custodian + "'")).isEqualTo(1);              // por permiso, no solo por rol admin
        assertThat(notices(" AND user_id = '" + student + "'")).isZero();
        assertThat(notices(" AND params->>0 = '11 B' AND params->>1 = '10 B'")).isEqualTo(2);

        String again = scheduledBackup(true);                                                 // sigue sin caber: no se repite el aviso
        assertThat(api.get(admin, "/api/tenant/backups/" + again)).bodyJson().extractingPath("$.stats.filesSkipped.reason").isEqualTo("too-large");
        assertThat(notices("")).isEqualTo(2);

        capAt(original.maxArchiveBytes());                                                    // vuelve a caber...
        assertThat(api.get(admin, "/api/tenant/backups/" + scheduledBackup(true))).bodyJson().extractingPath("$.includeFiles").isEqualTo(true);
        capAt(10);                                                                            // ...y deja de caber: aviso nuevo
        scheduledBackup(true);
        assertThat(notices("")).isEqualTo(4);
    }

    @Test
    void manualBackupOverTheCapStillFailsWithTheClearReason() {
        uploadFile(11);
        capAt(10);

        var r = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(r).hasStatus(202);
        var job = api.get(admin, "/api/tenant/backups/" + TenantApi.json(r, "$.id"));
        assertThat(job).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(job).bodyJson().extractingPath("$.error").asString().contains("backup-invalid").contains("exceed the maximum backup size");
        assertThat(notices("")).isZero();
    }

    @Test
    void scheduledBackupUnderTheCapStillIncludesTheFiles() {
        uploadFile(4);
        capAt(10);

        String id = scheduledBackup(true);

        var job = api.get(admin, "/api/tenant/backups/" + id);
        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(job).bodyJson().extractingPath("$.includeFiles").isEqualTo(true);
        assertThat(job).bodyJson().extractingPath("$.stats.files").isEqualTo(1);
        assertThat(job).bodyJson().doesNotHavePath("$.stats.filesSkipped");
        assertThat(notices("")).isZero();
    }
}
