package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Year;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Institución con un curso y una unidad creados por la API; los ítems SCORM, su actividad y el asset {@code .zip} {@code READY} se
 * insertan con JDBC (la API del paquete llega en la Tarea 5) y los bytes van a {@link InMemoryObjectStorage}. Todas las pruebas de
 * este paquete comparten el mismo contexto de Spring.
 */
@Import(ScormTestSupport.MemoryStorage.class)
abstract class ScormTestSupport extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired DataSource dataSource;
    @Autowired PackageStore packages;
    @Autowired ScormJobs jobs;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID course;
    UUID section;
    int nextPosition;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("scr");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        course = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"SCO1\",\"fullName\":\"SCORM 1\"}"), "$.id"));
        var s = api.post(admin, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"Unidad 1\"}");
        assertThat(s).hasStatus(201);
        section = UUID.fromString(TenantApi.json(s, "$.id"));
    }

    /** Un ítem SCORM en borrador con su actividad. */
    UUID scormItem() {
        UUID item = UUID.randomUUID();
        int position = nextPosition++;
        sql(j -> {
            j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, block) VALUES (?, ?, ?, ?, 'SCORM', 'Paquete', ?, 'RESOURCES')",
                    item, t.tenantId(), course, section, position);
            return j.update("INSERT INTO scorm_activity(item_id, tenant_id) VALUES (?, ?)", item, t.tenantId());
        });
        return item;
    }

    /** El {@code .zip} como asset {@code SCORM_PACKAGE} {@code READY} con su objeto en el almacén. */
    UUID zipAsset(Path zip) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(zip);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        UUID asset = UUID.randomUUID();
        String key = zipKey(asset);
        sql(j -> j.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose, owner_user_id, completed_at)
                VALUES (?, ?, ?, 'application/zip', ?, 'paquete.zip', 'PRIVATE', 'READY', 'SCORM_PACKAGE', ?, now())""",
                asset, t.tenantId(), key, bytes.length, t.adminUserId()));
        storage.put(key, "application/zip", bytes);
        return asset;
    }

    String zipKey(UUID asset) {
        return "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + asset;
    }

    /** Sube el {@code .zip} y crea el paquete en proceso (vigente o como reemplazo). */
    UUID newPackage(UUID item, Path zip, boolean current) {
        UUID asset = zipAsset(zip);
        return asTenant(() -> packages.insertProcessing(item, asset, current, t.adminUserId()));
    }

    String prefix(UUID pkg) {
        return "t/" + t.tenantId() + "/scorm/" + pkg + "/";
    }

    List<String> filesOf(UUID pkg) {
        return storage.listKeys(prefix(pkg));
    }

    PackageStore.PackageRow row(UUID pkg) {
        return asTenant(() -> packages.find(pkg)).orElseThrow();
    }

    <T> T asTenant(Supplier<T> action) {
        return TenantContext.runAs(t.tenantId(), action);
    }

    <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate raw = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            raw.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(raw);
        });
    }

    /** Un único valor de una consulta, con la institución actual en la conexión. */
    <T> T one(Class<T> type, String query, Object... args) {
        return sql(j -> j.queryForObject(query, type, args));
    }

    /** Un intento de la persona administradora sobre ese paquete (los intentos llegan en la Tarea 7). */
    UUID attempt(UUID item, UUID pkg, boolean finished) {
        UUID id = UUID.randomUUID();
        sql(j -> j.update("INSERT INTO scorm_attempt(id, tenant_id, item_id, user_id, number, package_id, finished_at) VALUES (?, ?, ?, ?, "
                + "(SELECT count(*) + 1 FROM scorm_attempt WHERE item_id = ? AND user_id = ?), ?, " + (finished ? "now()" : "NULL") + ")",
                id, t.tenantId(), item, t.adminUserId(), item, t.adminUserId(), pkg));
        return id;
    }
}
