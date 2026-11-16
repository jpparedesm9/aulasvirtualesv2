package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Reemplazar el paquete (spec §7) con intentos: el intento en curso sigue con su paquete, el nuevo usa el vigente y, si el paquete del
 * intento quedó no disponible y se volvió a subir, el intento se pasa al vigente con sus registros por {@code identifier} (★ decisión 9).
 */
class ScormReplacementTest extends ScormFixtures {

    @Autowired ScormProperties props;
    @Autowired ScormAttemptStore attempts;

    private String tokenPackage(MvcTestResult r) {
        String url = TenantApi.json(r, "$.playerUrl");
        String token = url.substring(url.indexOf("/player/") + "/player/".length());
        return ContentTokens.verify(props.signingKey(), token, Instant.now().getEpochSecond()).orElseThrow().packageId().toString();
    }

    private String attemptPackage(String attemptId) {
        return tenantQuery(String.class, "SELECT package_id::text FROM scorm_attempt WHERE id = ?::uuid", attemptId);
    }

    @Test
    void inProgressAttemptKeepsItsPackage() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        String first = currentPackage(item);
        var launch = launched(student, item);
        String attempt = TenantApi.json(launch, "$.attemptId");
        String sco = TenantApi.json(launch, "$.startScoId");
        committed(student, item, attempt, sco, 1, "{\"cmi.core.lesson_location\":\"p1\"}");

        String second = uploadReady(item, "una-12");
        assertThat(currentPackage(item)).isEqualTo(second);

        var again = launched(student, item);
        assertThat(TenantApi.<String>json(again, "$.attemptId")).isEqualTo(attempt);
        assertThat(tokenPackage(again)).isEqualTo(first);
        assertThat(attemptPackage(attempt)).isEqualTo(first);
        assertThat(TenantApi.<String>json(again, "$.startScoId")).isEqualTo(sco);
        assertThat(TenantApi.<String>json(again, "$.scos['" + sco + "'].cmi['cmi.core.lesson_location']")).isEqualTo("p1");
        // Sigue pudiendo guardar en el módulo de su paquete; uno del vigente no es de su intento.
        committed(student, item, attempt, sco, 2, "{\"cmi.core.lesson_location\":\"p2\"}");
        assertThat(commit(student, item, attempt, scoId(second, "I1"), 3, "{}", false)).hasStatus(404);
    }

    @Test
    void newAttemptUsesTheCurrentPackage() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        configure(item, "{\"maxAttempts\":2}");
        String first = currentPackage(item);
        var launch = launched(student, item);
        String a1 = TenantApi.json(launch, "$.attemptId");
        committed(student, item, a1, TenantApi.json(launch, "$.startScoId"), 1, "{\"cmi.core.lesson_status\":\"completed\"}");

        String second = uploadReady(item, "una-12");
        var review = launched(student, item);
        assertThat(TenantApi.<String>json(review, "$.mode")).isEqualTo("REVIEW");
        assertThat(tokenPackage(review)).as("la revisión, con el paquete del intento").isEqualTo(first);

        var next = launch(student, item, true);
        assertThat(next).as(TenantApi.body(next)).hasStatusOk();
        String a2 = TenantApi.json(next, "$.attemptId");
        assertThat(TenantApi.<Integer>json(next, "$.attemptNumber")).isEqualTo(2);
        assertThat(attemptPackage(a2)).isEqualTo(second);
        assertThat(tokenPackage(next)).isEqualTo(second);
        assertThat(TenantApi.<String>json(next, "$.startScoId")).isEqualTo(scoId(second, "I1"));
        assertThat(attemptPackage(a1)).isEqualTo(first);
    }

    @Test
    void unavailablePackageAttemptMovesToTheReuploadedOne() {
        String item = playableActivity("Actividad", "varios-12-anidado");
        String old = currentPackage(item);
        var launch = launched(student, item);
        String attempt = TenantApi.json(launch, "$.attemptId");
        committed(student, item, attempt, scoId(old, "I1"), 3, "{\"cmi.core.lesson_location\":\"tema-a\"}");
        committed(student, item, attempt, scoId(old, "I2"), 1, "{\"cmi.core.lesson_location\":\"tema-b\"}");

        // Restaurado sin archivos: el paquete queda no disponible y nadie puede lanzarlo.
        tenantSql(j -> j.update("UPDATE scorm_package SET status = 'UNAVAILABLE', unzipped_bytes = 0, file_count = 0 WHERE id = ?::uuid", old));
        var blocked = launch(student, item, false);
        assertThat(blocked).hasStatus(409);
        assertThat(TenantApi.<String>json(blocked, "$.code")).isEqualTo("SCORM_NOT_READY");

        // Se vuelve a subir (otro paquete, que solo trae I1): pasa a ser el vigente (R5) y el intento se muda a él.
        String fresh = uploadReady(item, "una-12-sin-maestria");
        assertThat(currentPackage(item)).isEqualTo(fresh);
        var moved = launched(student, item);
        assertThat(TenantApi.<String>json(moved, "$.attemptId")).isEqualTo(attempt);
        assertThat(TenantApi.<String>json(moved, "$.mode")).isEqualTo("NORMAL");
        assertThat(attemptPackage(attempt)).isEqualTo(fresh);
        assertThat(tokenPackage(moved)).isEqualTo(fresh);

        String i1 = scoId(fresh, "I1");
        assertThat(TenantApi.<Map<String, Object>>json(moved, "$.scos")).containsOnlyKeys(i1);
        assertThat(TenantApi.<Integer>json(moved, "$.scos['" + i1 + "'].seq")).as("el registro de I1 se trasladó").isEqualTo(3);
        assertThat(TenantApi.<String>json(moved, "$.scos['" + i1 + "'].cmi['cmi.core.lesson_location']")).isEqualTo("tema-a");
        List<String> tracked = tenantList("SELECT sco_id::text FROM scorm_track WHERE attempt_id = ?::uuid", attempt);
        assertThat(tracked).as("el de I2 no casa y se descarta").containsExactly(i1);

        committed(student, item, attempt, i1, 4, "{\"cmi.core.lesson_status\":\"completed\"}");
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE id = ?::uuid AND finished_at IS NOT NULL", attempt)).isEqualTo(1);
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE package_id = ?::uuid", old)).as("el viejo queda para el barrido").isZero();
    }

    /**
     * Tras restaurar, el reproceso puede dejar FAILED (fallo del almacén, cuota) un paquete que tenía intentos: el intento en curso también
     * se muda al vigente cuando se vuelve a subir, como con UNAVAILABLE (si no, respondería 409 para siempre).
     */
    @Test
    void failedPackageAttemptMovesToTheReuploadedOne() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        String old = currentPackage(item);
        var launch = launched(student, item);
        String attempt = TenantApi.json(launch, "$.attemptId");
        committed(student, item, attempt, scoId(old, "I1"), 2, "{\"cmi.core.lesson_location\":\"p2\"}");
        tenantSql(j -> j.update("UPDATE scorm_package SET status = 'FAILED', failure_reason = 'storage' WHERE id = ?::uuid", old));
        assertThat(launch(student, item, false)).hasStatus(409);

        String fresh = uploadReady(item, "una-12-sin-maestria");
        assertThat(currentPackage(item)).isEqualTo(fresh);
        var moved = launched(student, item);
        assertThat(TenantApi.<String>json(moved, "$.attemptId")).isEqualTo(attempt);
        assertThat(attemptPackage(attempt)).isEqualTo(fresh);
        assertThat(tokenPackage(moved)).isEqualTo(fresh);
        String i1 = scoId(fresh, "I1");
        assertThat(TenantApi.<String>json(moved, "$.scos['" + i1 + "'].cmi['cmi.core.lesson_location']")).isEqualTo("p2");
    }

    /** Un intento cuyo paquete sigue en proceso (reproceso tras restaurar) no se muda: espera a que quede listo. */
    @Test
    void processingPackageAttemptIsNotMoved() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        String old = currentPackage(item);
        String attempt = TenantApi.json(launched(student, item), "$.attemptId");
        String fresh = uploadReady(item, "una-12");
        tenantSql(j -> j.update("UPDATE scorm_package SET status = 'PROCESSING', claimed_at = now(), claim_token = gen_random_uuid() WHERE id = ?::uuid", old));
        assertThat(launch(student, item, false)).hasStatus(409);
        assertThat(attemptPackage(attempt)).isEqualTo(old);
        assertThat(currentPackage(item)).isEqualTo(fresh);
    }

    @Test
    void unavailablePackageWithoutReuploadKeepsTheAttemptBlocked() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        String old = currentPackage(item);
        String attempt = TenantApi.json(launched(student, item), "$.attemptId");
        tenantSql(j -> j.update("UPDATE scorm_package SET status = 'UNAVAILABLE' WHERE id = ?::uuid", old));
        assertThat(launch(student, item, false)).hasStatus(409);
        assertThat(attemptPackage(attempt)).isEqualTo(old);
    }

    @Test
    void anAttemptNeverTakesAPackageOfAnotherActivity() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        var launch = launched(student, item);
        String attempt = TenantApi.json(launch, "$.attemptId");
        String own = attemptPackage(attempt);
        UUID foreign = UUID.fromString(currentPackage(readyActivity("Otra", "una-12-sin-maestria")));

        TenantContext.runAs(t.tenantId(), () -> {
            assertThatThrownBy(() -> attempts.movePackage(UUID.fromString(attempt), foreign)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> attempts.insert(UUID.fromString(item), studentId, 9, foreign, false, Instant.now()))
                    .isInstanceOf(IllegalStateException.class);
        });
        assertThat(attemptPackage(attempt)).isEqualTo(own);
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE item_id = ?::uuid", item)).isEqualTo(1);
    }
}
