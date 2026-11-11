package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Entregas y calificación por paralelo. Paralelos A y B; a1 y a2 en A, b1 en B, s0 sin paralelo (todos con entrega); profeA
 * (asistente) en A, restringida cuando el curso está en SEPARATE; la docente del soporte no tiene paralelo y ve todo.
 */
class GradingByGroupFlowTest extends AssignmentFlowSupport {

    String groupA, groupB, a1, a2, b1, s0, profeA, item;
    UUID b1Id, s0Id;

    @BeforeEach
    void population() {
        groupA = createGroup("A");
        groupB = createGroup("B");
        a1 = studentId.toString();
        a2 = student2Id.toString();
        b1Id = UUID.fromString(api.createUser(admin, "alumnob1"));
        s0Id = UUID.fromString(api.createUser(admin, "alumnos0"));
        b1 = b1Id.toString();
        s0 = s0Id.toString();
        enrol(b1Id, "student");
        enrol(s0Id, "student");
        UUID profeAId = UUID.fromString(api.createUser(admin, "profea"));
        enrol(profeAId, "assistant");
        profeA = api.login("profea", "ClaveUser123");
        add(groupA, a1, a2, profeAId.toString());
        add(groupB, b1);
        item = published(cfg());
        assertThat(submitText(student, item, "a1")).hasStatusOk();
        assertThat(submitText(student2, item, "a2")).hasStatusOk();
        assertThat(submitText(api.login("alumnob1", "ClaveUser123"), item, "b1")).hasStatusOk();
        assertThat(submitText(api.login("alumnos0", "ClaveUser123"), item, "s0")).hasStatusOk();
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String subs() { return assignment(item) + "/submissions"; }

    private String createGroup(String name) {
        var r = api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void add(String group, String... userIds) {
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
    }

    private void separate() {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
    }

    private List<String> listed(String token, String query) {
        var r = api.get(token, subs() + query);
        assertThat(r).hasStatusOk();
        List<String> ids = TenantApi.json(r, "$.items[*].userId");
        return ids.stream().sorted().toList();
    }

    private static List<String> sorted(String... ids) { return List.of(ids).stream().sorted().toList(); }

    private int pending(String token) { return TenantApi.<Integer>json(api.get(token, assignment(item)), "$.pendingToGrade"); }

    @Test
    void aRestrictedTeacherListsOnlyHerStudents() {
        separate();
        assertThat(listed(profeA, "")).isEqualTo(sorted(a1, a2));
        assertThat(listed(profeA, "?status=pending")).isEqualTo(sorted(a1, a2));
        assertThat(listed(profeA, "?group=" + groupB)).isEmpty();
        assertThat(listed(profeA, "?group=none")).isEmpty();
        assertThat(listed(profeA, "?group=" + groupA)).isEqualTo(sorted(a1, a2));
    }

    @Test
    void paginationOverTheVisibleRosterDoesNotLeakOthers() {
        separate();
        var first = api.get(profeA, subs() + "?limit=1");
        assertThat(first).hasStatusOk();
        String cursor = TenantApi.json(first, "$.nextCursor");
        var second = api.get(profeA, subs() + "?limit=1&cursor=" + cursor);
        assertThat(TenantApi.<String>json(second, "$.nextCursor")).isNull();
        List<String> both = new java.util.ArrayList<>(TenantApi.<List<String>>json(first, "$.items[*].userId"));
        both.addAll(TenantApi.<List<String>>json(second, "$.items[*].userId"));
        assertThat(both).containsExactlyInAnyOrder(a1, a2);
    }

    @Test
    void pendingToGradeCountsOnlyWhatTheViewerSees() {
        separate();
        assertThat(pending(profeA)).isEqualTo(2);
        assertThat(pending(admin)).isEqualTo(4);
        assertThat(pending(teacher)).isEqualTo(4);
    }

    @Test
    void sheGetsA404ForASubmissionOfAnotherGroup() {
        separate();
        assertThat(api.get(profeA, subs() + "/" + a1)).hasStatusOk();
        var other = api.get(profeA, subs() + "/" + b1);
        assertThat(other).hasStatus(404);
        var missing = api.get(profeA, subs() + "/" + UUID.randomUUID());
        assertThat(missing).hasStatus(404);
        // mismo cuerpo salvo la ruta pedida: no se distingue «de otro paralelo» de «no existe»
        for (String field : List.of("code", "detail", "title", "type", "status")) {
            assertThat(TenantApi.<Object>json(other, "$." + field)).isEqualTo(TenantApi.<Object>json(missing, "$." + field));
        }
        assertThat(api.get(profeA, subs() + "/" + s0)).hasStatus(404);        // sin paralelo: tampoco es suyo
        assertThat(api.get(teacher, subs() + "/" + b1)).hasStatusOk();
    }

    @Test
    void sheCannotGradeOrReturnASubmissionOfAnotherGroup() {
        separate();
        assertThat(api.put(profeA, subs() + "/" + b1 + "/grade", "{\"points\":8,\"feedback\":\"x\"}")).hasStatus(404);
        assertThat(api.delete(profeA, subs() + "/" + b1 + "/grade")).hasStatus(404);
        assertThat(TenantApi.<Object>json(api.get(teacher, subs() + "/" + b1), "$.submission.points")).isNull();

        assertThat(api.put(teacher, subs() + "/" + b1 + "/grade", "{\"points\":5}")).hasStatusOk();
        assertThat(api.delete(profeA, subs() + "/" + b1 + "/grade")).hasStatus(404);
        assertThat(TenantApi.<Number>json(api.get(teacher, subs() + "/" + b1), "$.submission.points").intValue()).isEqualTo(5);

        assertThat(api.put(profeA, subs() + "/" + a1 + "/grade", "{\"points\":9}")).hasStatusOk();
        assertThat(api.delete(profeA, subs() + "/" + a1 + "/grade")).hasStatusOk();
    }

    @Test
    void theGroupFilterWorksForAnUnrestrictedTeacher() {
        separate();
        assertThat(listed(teacher, "?group=" + groupB)).isEqualTo(sorted(b1));
        assertThat(listed(teacher, "?group=none")).isEqualTo(sorted(s0));
        assertThat(api.get(teacher, subs() + "?group=nope")).hasStatus(422);
    }

    @Test
    void aCourseWithoutGroupsGradesExactlyAsBefore() {
        // sin SEPARATE nadie está restringido, aunque existan paralelos y la asistente pertenezca a uno
        assertThat(listed(profeA, "")).isEqualTo(sorted(a1, a2, b1, s0));
        assertThat(pending(profeA)).isEqualTo(4);
        assertThat(api.get(profeA, subs() + "/" + b1)).hasStatusOk();
        assertThat(api.put(profeA, subs() + "/" + b1 + "/grade", "{\"points\":7}")).hasStatusOk();
        assertThat(api.delete(profeA, subs() + "/" + b1 + "/grade")).hasStatusOk();
    }

    @Test
    void anUnrestrictedTeacherStillReachesTheSubmissionOfSomeoneNoLongerEnrolled() {
        separate();
        var enrolment = api.get(admin, course() + "/participants?size=200");
        String enrolmentId = TenantApi.<List<String>>json(enrolment, "$.content[?(@.user.id=='%s')].enrollmentId".formatted(s0)).get(0);
        assertThat(api.delete(admin, course() + "/enrollments/" + enrolmentId)).hasStatus(204);
        assertThat(api.get(teacher, subs() + "/" + s0)).hasStatusOk();
        assertThat(api.put(teacher, subs() + "/" + s0 + "/grade", "{\"points\":6}")).hasStatusOk();
        assertThat(api.get(profeA, subs() + "/" + s0)).hasStatus(404);
    }

    /** ADR-0108: quien sale de su paralelo pero sigue matriculada deja de ser visible para la docente de ese paralelo. */
    @Test
    void aStudentMovedOutOfHerSectionButStillEnrolledIsA404ForItsTeacher() {
        separate();
        assertThat(api.get(profeA, subs() + "/" + a2)).hasStatusOk();
        add(groupB, a2);                                       // un estudiante se mueve: deja A
        assertThat(api.get(profeA, subs() + "/" + a2)).hasStatus(404);
        assertThat(api.put(profeA, subs() + "/" + a2 + "/grade", "{\"points\":9}")).hasStatus(404);
        assertThat(listed(profeA, "")).isEqualTo(sorted(a1));
        assertThat(api.get(teacher, subs() + "/" + a2)).hasStatusOk();     // sigue matriculada
    }

    private void suspend(String userId) {
        var participants = api.get(admin, course() + "/participants?size=200");
        String enrolmentId = TenantApi.<List<String>>json(participants, "$.content[?(@.user.id=='%s')].enrollmentId".formatted(userId)).get(0);
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentId, "{\"suspended\":true}")).hasStatusOk();
    }

    @Test
    void sheStillGradesASuspendedStudentOfHerOwnGroup() {
        separate();
        suspend(a1);
        assertThat(api.get(profeA, subs() + "/" + a1)).hasStatusOk();
        assertThat(api.put(profeA, subs() + "/" + a1 + "/grade", "{\"points\":9}")).hasStatusOk();
        assertThat(api.delete(profeA, subs() + "/" + a1 + "/grade")).hasStatusOk();
    }

    @Test
    void sheStillGetsA404ForASuspendedStudentOfAnotherGroup() {
        separate();
        suspend(b1);
        assertThat(api.get(profeA, subs() + "/" + b1)).hasStatus(404);
        assertThat(api.put(profeA, subs() + "/" + b1 + "/grade", "{\"points\":9}")).hasStatus(404);
        assertThat(api.delete(profeA, subs() + "/" + b1 + "/grade")).hasStatus(404);
    }

    @Test
    void inVisibleModeAnAssignedAssistantListsAndGradesEveryone() {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"VISIBLE\"}")).hasStatusOk();
        assertThat(listed(profeA, "")).isEqualTo(sorted(a1, a2, b1, s0));
        assertThat(pending(profeA)).isEqualTo(4);
        assertThat(api.put(profeA, subs() + "/" + b1 + "/grade", "{\"points\":7}")).hasStatusOk();
    }
}
