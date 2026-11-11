package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Recordatorio de plazo (una sola vez, solo a quien no entregó, solo si está publicada) y barrido de subidas abandonadas. */
class AssignmentJobsTest extends AssignmentFlowSupport {

    private static final String REMINDER = "assignment.reminder";

    @Autowired AssignmentJobs jobs;

    private static String iso(Instant at) { return at.truncatedTo(ChronoUnit.SECONDS).toString(); }

    private String dueIn(Duration d) {
        Map<String, Object> body = cfg();
        body.put("dueAt", iso(Instant.now().plus(d)));
        return published(body);
    }

    private void tick(Instant at) { TenantContext.runAs(t.tenantId(), () -> jobs.tick(at)); }

    private List<String> notices(String token) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type=='" + REMINDER + "')].link");
    }

    private boolean reminded(String item) {
        boolean[] r = new boolean[1];
        tenantSql(j -> r[0] = Boolean.TRUE.equals(j.queryForObject(
                "SELECT reminder_sent_at IS NOT NULL FROM assignment_activity WHERE item_id = ?", Boolean.class, UUID.fromString(item))));
        return r[0];
    }

    @Test
    void reminderGoesOnlyToStudentsWithoutASubmissionAndOnlyOnce() {
        String item = dueIn(Duration.ofHours(10));
        assertThat(submitText(student, item, "ya entregué")).hasStatusOk();

        tick(Instant.now());
        tick(Instant.now().plusSeconds(60));

        assertThat(notices(student)).isEmpty();
        assertThat(notices(student2)).containsExactly("/courses/" + courseId + "/learn?item=" + item);
        assertThat(notices(teacher)).isEmpty();
        assertThat(reminded(item)).isTrue();
    }

    @Test
    void reminderWaitsForTheWindow() {
        String item = dueIn(Duration.ofHours(30));
        tick(Instant.now());
        assertThat(notices(student)).isEmpty();
        assertThat(reminded(item)).isFalse();
        tick(Instant.now().plus(Duration.ofHours(7)));      // faltan 23 h
        assertThat(notices(student)).hasSize(1);
        assertThat(reminded(item)).isTrue();
    }

    @Test
    void unpublishedAssignmentIsNeitherNotifiedNorClaimed() {
        Map<String, Object> body = cfg();
        body.put("dueAt", iso(Instant.now().plus(Duration.ofHours(5))));
        String item = createDraft(section("Unidad", true), body);       // ítem en borrador

        tick(Instant.now());
        assertThat(notices(student)).isEmpty();
        assertThat(reminded(item)).isFalse();

        publishItem(item);                                             // publicada después: el aviso aún llega
        tick(Instant.now());
        assertThat(notices(student)).hasSize(1);
        assertThat(reminded(item)).isTrue();
    }

    @Test
    void noReminderIsSentForAReadOnlyCourse() {
        String item = dueIn(Duration.ofHours(5));
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        tick(Instant.now());
        assertThat(notices(student)).isEmpty();
        assertThat(reminded(item)).isFalse();                          // no queda reclamado

        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        tick(Instant.now());                                           // reabierto antes del plazo: sale
        assertThat(notices(student)).hasSize(1);
        assertThat(reminded(item)).isTrue();
    }

    @Test
    void nobodyToNotifyStillClaimsWithoutPublishing() {
        String item = dueIn(Duration.ofHours(5));
        assertThat(submitText(student, item, "a")).hasStatusOk();
        assertThat(submitText(student2, item, "b")).hasStatusOk();
        tick(Instant.now());
        assertThat(notices(student)).isEmpty();
        assertThat(notices(student2)).isEmpty();
        assertThat(reminded(item)).isTrue();
    }

    @Test
    void gradedSubmissionAlsoCountsAsDelivered() {
        String item = dueIn(Duration.ofHours(5));
        assertThat(submitText(student, item, "a")).hasStatusOk();
        assertThat(api.put(teacher, assignment(item) + "/submissions/" + studentId + "/grade", "{\"points\":5,\"feedback\":\"ok\"}"))
                .hasStatusOk();
        tick(Instant.now());
        assertThat(notices(student)).isEmpty();
        assertThat(notices(student2)).hasSize(1);
    }

    @Test
    void changingTheDueDateReArmsTheReminder() {
        String item = dueIn(Duration.ofHours(5));
        tick(Instant.now());
        assertThat(notices(student)).hasSize(1);
        Map<String, Object> patch = new java.util.LinkedHashMap<>();
        patch.put("dueAt", iso(Instant.now().plus(Duration.ofHours(8))));
        assertThat(api.patch(teacher, assignment(item), json(patch))).hasStatusOk();
        assertThat(reminded(item)).isFalse();
        tick(Instant.now());
        assertThat(notices(student)).hasSize(2);
    }

    // ------------------------------------------------------------------ subidas abandonadas

    @Test
    void orphanUploadsAreSweptOnlyWhenOldAndUnattached() {
        String item = published(cfg());
        String attached = uploadFile(student, item, "entregado.pdf");
        assertThat(submit(student, item, null, null, List.of(attached))).hasStatusOk();
        String abandoned = uploadFile(student2, item, "abandonado.pdf");
        UUID foreign = directAsset(studentId, "otro.pdf", AssetPurpose.COURSE_MATERIAL);

        int fresh = TenantContext.runAs(t.tenantId(), () -> jobs.cleanupOrphans(Instant.now()));
        assertThat(fresh).isZero();                                      // recién subido: aún puede entregarse
        assertThat(assetExists(abandoned)).isTrue();

        int swept = TenantContext.runAs(t.tenantId(), () -> jobs.cleanupOrphans(Instant.now().plus(Duration.ofHours(25))));
        assertThat(swept).isEqualTo(1);
        assertThat(assetExists(abandoned)).isFalse();
        assertThat(objectExists(abandoned)).isFalse();
        assertThat(assetExists(attached)).isTrue();                      // con fila de archivo: se conserva
        assertThat(objectExists(attached)).isTrue();
        assertThat(assetExists(foreign.toString())).isTrue();            // otro propósito: no es de las tareas

        int again = TenantContext.runAs(t.tenantId(), () -> jobs.cleanupOrphans(Instant.now().plus(Duration.ofHours(25))));
        assertThat(again).isZero();                                      // idempotente
    }
}
