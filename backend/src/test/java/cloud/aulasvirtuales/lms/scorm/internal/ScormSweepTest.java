package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemDeleting;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El barrido borra de R2 los paquetes que ya no son vigentes ni tienen intentos, pasado el tiempo mínimo, junto con su {@code .zip} y
 * sus filas; borrar el ítem se lleva todos sus paquetes (filas por la cascada, archivos y {@code .zip} tras el commit).
 */
class ScormSweepTest extends ScormTestSupport {

    private static final Duration MIN_AGE = Duration.ofHours(24);

    /** Un paquete vigente procesado y su reemplazo ya vigente: el primero queda reemplazado. */
    private UUID[] replaced(UUID item) {
        UUID old = newPackage(item, ScormTestZips.zip("una-12"), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        UUID fresh = newPackage(item, ScormTestZips.zip("una-12"), false);
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(row(old).supersededAt()).isNotNull();
        assertThat(filesOf(old)).isNotEmpty();
        return new UUID[]{old, fresh};
    }

    private int sweepAt(Instant now) {
        return asTenant(() -> jobs.sweep(now));
    }

    private boolean exists(UUID pkg) {
        return sql(j -> j.queryForObject("SELECT count(*) FROM scorm_package WHERE id = ?", Integer.class, pkg)) == 1;
    }

    private boolean assetExists(UUID asset) {
        return sql(j -> j.queryForObject("SELECT count(*) FROM asset WHERE id = ?", Integer.class, asset)) == 1;
    }

    @Test
    void sweepsSupersededPackagesWithoutAttempts() {
        UUID item = scormItem();
        UUID[] p = replaced(item);
        UUID oldAsset = row(p[0]).assetId();

        assertThat(sweepAt(Instant.now().plus(MIN_AGE).plusSeconds(60))).isEqualTo(1);

        assertThat(filesOf(p[0])).isEmpty();
        assertThat(exists(p[0])).isFalse();
        assertThat(assetExists(oldAsset)).isFalse();
        assertThat(storage.exists(zipKey(oldAsset))).isFalse();
        assertThat(one(Integer.class, "SELECT count(*) FROM scorm_sco WHERE package_id = ?", p[0])).isZero();
        // el vigente sigue intacto
        assertThat(filesOf(p[1])).isNotEmpty();
        assertThat(row(p[1]).current()).isTrue();
        assertThat(storage.exists(zipKey(row(p[1]).assetId()))).isTrue();
    }

    @Test
    void neverSweepsAPackageWithAttempts() {
        UUID item = scormItem();
        UUID[] p = replaced(item);
        attempt(item, p[0], true);

        assertThat(sweepAt(Instant.now().plus(MIN_AGE).plusSeconds(60))).isZero();
        assertThat(exists(p[0])).isTrue();
        assertThat(filesOf(p[0])).isNotEmpty();
        assertThat(storage.exists(zipKey(row(p[0]).assetId()))).isTrue();
    }

    @Test
    void neverSweepsTheCurrentOne() {
        UUID item = scormItem();
        UUID pkg = newPackage(item, ScormTestZips.zip("una-12"), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        // tampoco un vigente que falló
        UUID failedItem = scormItem();
        UUID failed = newPackage(failedItem, ScormTestZips.notAZip(), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(row(failed).status()).isEqualTo("FAILED");

        assertThat(sweepAt(Instant.now().plus(Duration.ofDays(30)))).isZero();
        assertThat(exists(pkg)).isTrue();
        assertThat(exists(failed)).isTrue();
        assertThat(filesOf(pkg)).isNotEmpty();
    }

    @Test
    void waitsTheMinimumAge() {
        UUID item = scormItem();
        UUID[] p = replaced(item);

        assertThat(sweepAt(Instant.now().plus(MIN_AGE).minusSeconds(60))).isZero();
        assertThat(exists(p[0])).isTrue();
        assertThat(filesOf(p[0])).isNotEmpty();

        // un reemplazo que falló cuenta desde su creación
        UUID failedReplacement = newPackage(item, ScormTestZips.notAZip(), false);
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(row(failedReplacement).failureReason()).isEqualTo("not-zip");
        assertThat(sweepAt(Instant.now().plus(MIN_AGE).minusSeconds(60))).isZero();
        assertThat(sweepAt(Instant.now().plus(MIN_AGE).plusSeconds(60))).isEqualTo(2);
        assertThat(exists(failedReplacement)).isFalse();
        assertThat(exists(p[0])).isFalse();
    }

    @Test
    void deletingTheItemRemovesPackagesFilesAndZipAfterCommit() {
        UUID item = scormItem();
        UUID[] p = replaced(item);
        attempt(item, p[0], true);
        UUID oldAsset = row(p[0]).assetId(), currentAsset = row(p[1]).assetId();

        assertThat(api.delete(admin, "/api/tenant/items/" + item)).hasStatus(204);

        assertThat(exists(p[0])).isFalse();
        assertThat(exists(p[1])).isFalse();
        assertThat(one(Integer.class, "SELECT count(*) FROM scorm_attempt WHERE item_id = ?", item)).isZero();
        assertThat(filesOf(p[0])).isEmpty();
        assertThat(filesOf(p[1])).isEmpty();
        assertThat(assetExists(oldAsset)).isFalse();
        assertThat(assetExists(currentAsset)).isFalse();
        assertThat(storage.exists(zipKey(oldAsset))).isFalse();
        assertThat(storage.exists(zipKey(currentAsset))).isFalse();
    }

    /** Si la transacción del borrado se deshace, nada del almacén se toca: los archivos y el {@code .zip} se borran tras el commit. */
    @Test
    void aRolledBackItemDeletionLeavesTheFiles() {
        UUID item = scormItem();
        UUID pkg = newPackage(item, ScormTestZips.zip("una-12"), true);
        asTenant(() -> jobs.processPending(Instant.now()));
        UUID asset = row(pkg).assetId();

        asTenant(() -> new TransactionTemplate(txManager).execute(s -> {
            events.publishEvent(new ItemDeleting(course, item, ItemKind.SCORM));
            s.setRollbackOnly();
            return null;
        }));

        assertThat(filesOf(pkg)).isNotEmpty();
        assertThat(storage.exists(zipKey(asset))).isTrue();
        assertThat(assetExists(asset)).isTrue();
    }

    @Autowired PlatformTransactionManager txManager;
    @Autowired ApplicationEventPublisher events;
}
