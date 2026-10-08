package cloud.aulasvirtuales.lms.backup.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Un respaldo con archivos que superaría el tope de importación (app.backup.max-archive-bytes) falla pronto y con motivo claro. */
@Import(BackupFilesCapTest.MemoryStorage.class)
@TestPropertySource(properties = "app.backup.max-archive-bytes=10")
class BackupFilesCapTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired Assets assets;

    @Test
    void backupWithFilesFailsEarlyWhenTheFilesExceedTheImportCap() {
        var t = fixtures.provision("bakcap");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        var ticket = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("logo.png", "image/png", 11, UploadRequest.Visibility.PRIVATE), t.adminUserId()));
        storage.put("t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + ticket.assetId(), "image/png", new byte[11]);
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));

        var withFiles = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(withFiles).hasStatus(202);
        var job = api.get(admin, "/api/tenant/backups/" + TenantApi.json(withFiles, "$.id"));
        assertThat(job).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(job).bodyJson().extractingPath("$.error").asString().contains("backup-invalid").contains("exceed the maximum backup size");

        var withoutFiles = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(withoutFiles, "$.id")))
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
    }
}
