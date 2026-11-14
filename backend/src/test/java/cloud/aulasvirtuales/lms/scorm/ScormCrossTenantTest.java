package cloud.aulasvirtuales.lms.scorm;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.internal.PackageStore;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Aislamiento entre instituciones (RLS forzada) en lo propio de SCORM: el trabajo de fondo de una institución nunca reclama ni barre los
 * paquetes de otra, y el lanzamiento y el {@code commit} con ids de otra institución responden 404 sin tocar nada.
 */
class ScormCrossTenantTest extends ScormFixtures {

    @Autowired PackageStore packages;

    /** Lo que queda de la institución A antes de sembrar la B (los campos de {@link ScormFixtures} pasan a ser los de B). */
    private record TenantA(TestFixtures.ProvisionedTenant t, String courseId, String item, String pkg, String attempt, String sco) { }

    private TenantA seedA() {
        String item = playableActivity("A", "una-12-sin-maestria");
        String pkg = currentPackage(item);
        var launch = launched(student, item);
        String attempt = TenantApi.json(launch, "$.attemptId");
        String sco = TenantApi.json(launch, "$.startScoId");
        committed(student, item, attempt, sco, 1, "{\"cmi.core.lesson_location\":\"de-a\"}");
        return new TenantA(t, courseId, item, pkg, attempt, sco);
    }

    private <T> T as(TestFixtures.ProvisionedTenant tenant, java.util.function.Supplier<T> action) {
        return TenantContext.runAs(tenant.tenantId(), action);
    }

    @Test
    void theBackgroundJobOfOneInstitutionNeverClaimsOrSweepsAnotherOnes() {
        String pkgA = upload(newScorm("A1"), ScormTestZips.zip("una-12"));   // vigente en proceso y más antiguo que el de B
        String failedA = upload(newScorm("A2"), ScormTestZips.zip("una-12"));   // fallido, no vigente y viejo: barrible en A
        tenantSql(j -> j.update("""
                UPDATE scorm_package SET status = 'FAILED', failure_reason = 'not-zip', is_current = false, created_at = now() - interval '30 days'
                 WHERE id = ?::uuid""", failedA));
        TestFixtures.ProvisionedTenant a = t;

        seedScormCourse();   // institución B
        String pkgB = upload(newScorm("B"), ScormTestZips.zip("una-12"));

        var claimed = as(t, () -> packages.claimNext(Instant.now(), Duration.ofMinutes(30))).orElseThrow();
        assertThat(claimed.packageId().toString()).as("B reclama el suyo, no el más antiguo de A").isEqualTo(pkgB);
        assertThat(as(t, () -> packages.claimNext(Instant.now(), Duration.ofMinutes(30)))).isEmpty();
        assertThat(as(t, () -> packages.find(UUID.fromString(pkgA)))).isEmpty();
        assertThat(as(t, () -> packages.sweepable(Instant.now()))).extracting(PackageRow::id).doesNotContain(UUID.fromString(failedA));

        assertThat(as(a, () -> packages.sweepable(Instant.now()))).extracting(PackageRow::id).contains(UUID.fromString(failedA));
        t = a;
        assertThat(tenantQuery(Integer.class, "SELECT claim_count FROM scorm_package WHERE id = ?::uuid", pkgA)).as("A sin reclamar").isZero();
    }

    @Test
    void launchAndCommitWithAnotherInstitutionsIdsAre404() {
        TenantA a = seedA();

        seedScormCourse();   // institución B, con su propia actividad e intento
        String itemB = playableActivity("B", "una-12-sin-maestria");
        var launchB = launched(student, itemB);
        String attemptB = TenantApi.json(launchB, "$.attemptId");
        String scoB = TenantApi.json(launchB, "$.startScoId");

        // la ruta de A entera desde B
        String pathA = "/api/tenant/courses/" + a.courseId() + "/scorm/" + a.item();
        assertThat(api.post(student, pathA + "/launch", "{}")).hasStatus(404);
        assertThat(api.put(student, pathA + "/attempts/" + a.attempt() + "/scos/" + a.sco(),
                "{\"seq\":2,\"changes\":{\"cmi.core.lesson_location\":\"de-b\"},\"terminate\":false}")).hasStatus(404);
        // el intento o el módulo de A bajo la actividad de B
        assertThat(commit(student, itemB, a.attempt(), scoB, 2, "{\"cmi.core.lesson_location\":\"de-b\"}", false)).hasStatus(404);
        assertThat(commit(student, itemB, attemptB, a.sco(), 2, "{\"cmi.core.lesson_location\":\"de-b\"}", false)).hasStatus(404);
        // y la persona administradora de B tampoco ve A
        assertThat(api.get(admin, pathA)).hasStatus(404);

        t = a.t();   // de vuelta en A: nada cambió
        assertThat(tenantQuery(Integer.class, "SELECT seq FROM scorm_track WHERE attempt_id = ?::uuid", a.attempt())).isEqualTo(1);
        assertThat(tenantQuery(String.class, "SELECT cmi ->> 'cmi.core.lesson_location' FROM scorm_track WHERE attempt_id = ?::uuid",
                a.attempt())).isEqualTo("de-a");
    }
}
