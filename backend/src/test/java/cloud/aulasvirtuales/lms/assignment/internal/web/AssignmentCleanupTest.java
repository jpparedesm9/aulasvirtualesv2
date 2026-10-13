package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Borrar el ítem, la sección o el curso no deja filas de la tarea, de entregas, de archivos ni assets (fila ni objeto de S3). */
class AssignmentCleanupTest extends AssignmentFlowSupport {

    private long count(String sql, Object... args) {
        long[] n = new long[1];
        tenantSql(j -> n[0] = j.queryForObject(sql, Long.class, args));
        return n[0];
    }

    private long assignmentAssets() { return count("SELECT count(*) FROM asset WHERE purpose = 'ASSIGNMENT_SUBMISSION'"); }

    /** Tarea publicada en {@code sectionId} con dos entregas con archivos (una con dos); devuelve ítem y assets. */
    private record Seeded(String item, List<String> assetIds) { }

    private Seeded seed(String sectionId) {
        String item = createDraft(sectionId, cfg());
        publishItem(item);
        String a = uploadFile(student, item, "a.pdf");
        String b = uploadFile(student, item, "b.pdf");
        String c = uploadFile(student2, item, "c.pdf");
        assertThat(submit(student, item, "texto", null, List.of(a, b))).hasStatusOk();
        assertThat(submit(student2, item, null, null, List.of(c))).hasStatusOk();
        return new Seeded(item, List.of(a, b, c));
    }

    private void assertGone(Seeded s) {
        UUID item = UUID.fromString(s.item());
        assertThat(count("SELECT count(*) FROM assignment_activity WHERE item_id = ?", item)).isZero();
        assertThat(count("SELECT count(*) FROM assignment_submission WHERE item_id = ?", item)).isZero();
        assertThat(count("SELECT count(*) FROM assignment_submission_file")).isZero();
        assertThat(assignmentAssets()).isZero();
        for (String id : s.assetIds()) {
            assertThat(assetExists(id)).isFalse();
            assertThat(objectExists(id)).isFalse();         // el objeto sale tras el commit
        }
    }

    @Test
    void deletingTheItemRemovesSubmissionsFilesAndAssets() {
        Seeded s = seed(section("Unidad", true));
        assertThat(assignmentAssets()).isEqualTo(3);
        assertThat(api.delete(teacher, "/api/tenant/items/" + s.item())).hasStatus(204);
        assertGone(s);
    }

    @Test
    void deletingTheSectionRemovesThem() {
        String section = section("Unidad", true);
        Seeded s = seed(section);
        assertThat(api.delete(teacher, "/api/tenant/sections/" + section)).hasStatus(204);
        assertGone(s);
    }

    @Test
    void deletingTheCourseRemovesThem() {
        Seeded s = seed(section("Unidad", true));
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertGone(s);
    }

    @Test
    void anotherAssignmentKeepsItsFilesWhenOneItemIsDeleted() {
        String section = section("Unidad", true);
        Seeded gone = seed(section);
        Seeded kept = seed(section);
        assertThat(api.delete(teacher, "/api/tenant/items/" + gone.item())).hasStatus(204);
        for (String id : kept.assetIds()) {
            assertThat(assetExists(id)).isTrue();
            assertThat(objectExists(id)).isTrue();
        }
        for (String id : gone.assetIds()) assertThat(assetExists(id)).isFalse();
        assertThat(count("SELECT count(*) FROM assignment_submission_file")).isEqualTo(3);
    }

    @Test
    void storageFailureDoesNotRollBackTheDeletion() {
        Seeded s = seed(section("Unidad", true));
        storage.failDeletes(true);
        try {
            assertThat(api.delete(teacher, "/api/tenant/items/" + s.item())).hasStatus(204);
        } finally {
            storage.failDeletes(false);
        }
        assertThat(count("SELECT count(*) FROM assignment_activity WHERE item_id = ?", UUID.fromString(s.item()))).isZero();
        assertThat(assignmentAssets()).isZero();            // la fila del asset sí salió; el objeto queda para el barrido de S3
    }
}
