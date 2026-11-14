package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.shared.backup.TenantRestored;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Restaurar: la versión descomprimida no viaja. Cada paquete con {@code .zip} vuelve a {@code PROCESSING} y el trabajo lo descomprime en
 * el prefijo de la institución nueva, conservando los módulos (y el seguimiento que los referencia); sin archivos queda
 * {@code UNAVAILABLE}. Un paquete ya reemplazado nunca vuelve a ser el vigente.
 */
class ScormRestoreTest extends ScormTestSupport {

    @Autowired Environment env;
    @Autowired ApplicationEventPublisher events;

    /** Un paquete procesado con un intento terminado y su seguimiento en el único módulo. */
    private record Seeded(UUID item, UUID pkg, UUID asset, UUID sco, UUID attempt, UUID track) { }

    private Seeded seedProcessedPackageWithTracking() {
        UUID item = scormItem();
        UUID pkg = newPackage(item, ScormTestZips.zip("una-12"), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(row(pkg).status()).isEqualTo("READY");
        UUID sco = asTenant(() -> packages.scos(pkg)).get(0).id();
        UUID attempt = attempt(item, pkg, true);
        UUID track = UUID.randomUUID();
        sql(j -> j.update("INSERT INTO scorm_track(id, tenant_id, attempt_id, sco_id, completion, success, score) VALUES (?, ?, ?, ?, 'COMPLETED', 'PASSED', 0.85)",
                track, t.tenantId(), attempt, sco));
        return new Seeded(item, pkg, row(pkg).assetId(), sco, attempt, track);
    }

    /** Respalda la institución actual, la borra y restaura el respaldo en otra nueva de la misma base; {@code t} pasa a ser la nueva. */
    private void backupDeleteAndRestoreElsewhere(boolean withFiles) {
        var r = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":%s}".formatted(withFiles));
        assertThat(r).hasStatus(202);
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        byte[] bytes = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + TenantApi.<String>json(r, "$.id") + ".zip");
        // los UUID de las filas ya existirían en la institución de origen (misma base): se borra antes de restaurar en la nueva
        SingleConnectionDataSource su = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        try {
            new JdbcTemplate(su).update("DELETE FROM tenant WHERE id = ?", t.tenantId());
        } finally {
            su.destroy();
        }

        TestFixtures.ProvisionedTenant other = fixtures.provision("scr-r");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        var ticket = otherApi.post(otherAdmin, "/api/tenant/backups/uploads", "{\"filename\":\"x.zip\",\"sizeBytes\":%d}".formatted(bytes.length));
        String importId = TenantApi.json(ticket, "$.jobId");
        storage.put("t/" + other.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", bytes);
        assertThat(otherApi.post(otherAdmin, "/api/tenant/backups/" + importId + "/complete", "{}")).hasStatus(202);
        var restore = otherApi.post(otherAdmin, "/api/tenant/backups/" + importId + "/restore", "{\"confirm\":\"%s\"}".formatted(other.slug()));
        assertThat(restore).hasStatus(202);
        String restoreId = TenantApi.json(restore, "$.id");

        t = other;
        assertThat(one(String.class, "SELECT status || coalesce(':' || error, '') FROM backup_job WHERE id = ?::uuid", restoreId))
                .isEqualTo("COMPLETED");
    }

    @Test
    void restoreWithFilesReprocessesIntoTheNewPrefix() {
        UUID source = t.tenantId();
        Seeded s = seedProcessedPackageWithTracking();
        long unzipped = row(s.pkg()).unzippedBytes();

        backupDeleteAndRestoreElsewhere(true);

        PackageRow requeued = row(s.pkg());
        assertThat(requeued.status()).isEqualTo("PROCESSING");
        assertThat(requeued.current()).isTrue();
        assertThat(requeued.unzippedBytes()).isZero();     // no cuenta dos veces mientras se vuelve a descomprimir
        assertThat(one(String.class, "SELECT storage_key FROM asset WHERE id = ?", s.asset()))
                .startsWith("t/" + t.tenantId() + "/");
        assertThat(filesOf(s.pkg())).isEmpty();

        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isEqualTo(1);

        PackageRow ready = row(s.pkg());
        assertThat(ready.status()).isEqualTo("READY");
        assertThat(ready.current()).isTrue();
        assertThat(ready.unzippedBytes()).isEqualTo(unzipped);
        assertThat(filesOf(s.pkg())).containsExactlyInAnyOrder(prefix(s.pkg()) + "imsmanifest.xml", prefix(s.pkg()) + "index.html");
        assertThat(prefix(s.pkg())).doesNotContain(source.toString());
        // los módulos se actualizan por identificador conservando su id: el seguimiento restaurado sigue enlazado
        assertThat(asTenant(() -> packages.scos(s.pkg()))).singleElement().satisfies(sco -> assertThat(sco.id()).isEqualTo(s.sco()));
        assertThat(one(UUID.class, "SELECT sco_id FROM scorm_track WHERE id = ?", s.track())).isEqualTo(s.sco());
        assertThat(one(UUID.class, "SELECT package_id FROM scorm_attempt WHERE id = ?", s.attempt())).isEqualTo(s.pkg());
    }

    @Test
    void restoreWithoutFilesLeavesThePackageUnavailable() {
        Seeded s = seedProcessedPackageWithTracking();

        backupDeleteAndRestoreElsewhere(false);
        assertThat(row(s.pkg()).status()).isEqualTo("PROCESSING");

        asTenant(() -> jobs.processPending(Instant.now()));

        PackageRow r = row(s.pkg());
        assertThat(r.status()).isEqualTo("UNAVAILABLE");
        assertThat(r.current()).isTrue();
        assertThat(r.unzippedBytes()).isZero();
        assertThat(filesOf(s.pkg())).isEmpty();
        // el seguimiento sigue ahí
        assertThat(one(UUID.class, "SELECT sco_id FROM scorm_track WHERE id = ?", s.track())).isEqualTo(s.sco());
    }

    /** R4: reencolar al restaurar nunca vuelve vigente un paquete ya reemplazado (que sigue por sus intentos). */
    @Test
    void requeuedSupersededPackageNeverBecomesCurrentAgain() {
        UUID item = scormItem();
        UUID old = newPackage(item, ScormTestZips.zip("una-12"), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        attempt(item, old, true);
        UUID fresh = newPackage(item, ScormTestZips.zip("dos-2004-3a"), false);
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(row(fresh).current()).isTrue();

        asTenant(() -> {
            events.publishEvent(new TenantRestored(t.tenantId(), Instant.now()));
            return null;
        });
        assertThat(row(old).status()).isEqualTo("PROCESSING");
        assertThat(row(fresh).status()).isEqualTo("PROCESSING");
        // el reemplazado se procesa primero (es el más antiguo) y no desplaza al vigente
        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isEqualTo(2);

        assertThat(row(fresh).current()).isTrue();
        assertThat(row(fresh).status()).isEqualTo("READY");
        assertThat(row(old).current()).isFalse();
        assertThat(row(old).status()).isEqualTo("READY");
        assertThat(asTenant(() -> packages.current(item))).get().extracting(PackageRow::id).isEqualTo(fresh);
    }

    @Test
    void requeueSkipsFailedPackagesAndPackagesWithoutZip() {
        UUID item = scormItem();
        UUID failed = newPackage(item, ScormTestZips.notAZip(), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        UUID noZipItem = scormItem();
        UUID noZip = newPackage(noZipItem, ScormTestZips.zip("una-12"), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        sql(j -> j.update("UPDATE scorm_package SET asset_id = NULL WHERE id = ?", noZip));

        assertThat(asTenant(() -> packages.requeueAll())).isZero();
        assertThat(row(failed).status()).isEqualTo("FAILED");
        assertThat(row(noZip).status()).isEqualTo("READY");
    }
}
