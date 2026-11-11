package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** La regla de visibilidad por paralelo ({@link CourseGroups}) y la lista de participantes que la usa. */
class GroupVisibilityFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired CourseGroups courseGroups;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;
    String groupA, groupB;
    String a1, a2, b1, s0;
    String profeA, profeAB, profeLibre;
    String tokenA, tokenAB, tokenLibre;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gvf");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT101\",\"fullName\":\"Curso MAT101\"}"), "$.id");
        groupA = createGroup("A");
        groupB = createGroup("B");
        a1 = enrolled("alumnoa1", "student");
        a2 = enrolled("alumnoa2", "student");
        b1 = enrolled("alumnob1", "student");
        s0 = enrolled("alumnos0", "student");
        profeA = enrolled("profea", "assistant");
        profeAB = enrolled("profeab", "assistant");
        profeLibre = enrolled("profelibre", "assistant");
        add(groupA, a1, a2, profeA, profeAB);
        add(groupB, b1, profeAB);
        tokenA = api.login("profea", "ClaveUser123");
        tokenAB = api.login("profeab", "ClaveUser123");
        tokenLibre = api.login("profelibre", "ClaveUser123");
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String createGroup(String name) {
        var r = api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String enrolled(String login, String role) {
        String id = api.createUser(admin, login);
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(id, role))).hasStatus(201);
        return id;
    }

    private void add(String group, String... userIds) {
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
    }

    private void mode(String mode) {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"%s\"}".formatted(mode))).hasStatusOk();
    }

    /** Ids de usuario de las filas de participantes (con repetidos, una por matrícula). */
    private List<String> rows(String token, String query) {
        var r = api.get(token, course() + "/participants?size=200" + query);
        assertThat(r).hasStatusOk();
        net.minidev.json.JSONArray ids = TenantApi.json(r, "$.content[*].user.id");
        return ids.stream().map(Object::toString).toList();
    }

    private List<String> students(String token, String query) {
        return rows(token, query).stream().filter(id -> Set.of(a1, a2, b1, s0).contains(id)).sorted().toList();
    }

    private static List<String> sorted(String... ids) { return List.of(ids).stream().sorted().toList(); }

    private <T> T asTenant(Supplier<T> work) { return TenantContext.runAs(t.tenantId(), work); }

    private List<String> visible(String viewer, UUID group) {
        return asTenant(() -> courseGroups.visibleStudentIds(UUID.fromString(viewer), UUID.fromString(courseId), group)).stream()
                .map(UUID::toString).sorted().toList();
    }

    @Test
    void inModeNoneNobodyIsRestricted() {
        assertThat(students(tokenA, "")).isEqualTo(sorted(a1, a2, b1, s0));
        assertThat(asTenant(() -> courseGroups.isRestricted(UUID.fromString(profeA), UUID.fromString(courseId)))).isFalse();
    }

    @Test
    void inModeVisibleNobodyIsRestricted() {
        mode("VISIBLE");
        assertThat(students(tokenA, "")).isEqualTo(sorted(a1, a2, b1, s0));
        assertThat(asTenant(() -> courseGroups.isRestricted(UUID.fromString(profeA), UUID.fromString(courseId)))).isFalse();
    }

    @Test
    void inSeparateAnAssignedTeacherSeesOnlyHerGroups() {
        mode("SEPARATE");
        assertThat(students(tokenA, "")).isEqualTo(sorted(a1, a2));
        assertThat(students(tokenAB, "")).isEqualTo(sorted(a1, a2, b1));
        assertThat(visible(profeA, null)).isEqualTo(sorted(a1, a2));
        assertThat(visible(profeAB, null)).isEqualTo(sorted(a1, a2, b1));
    }

    @Test
    void inSeparateAnUnassignedTeacherAndTheAdminSeeEveryone() {
        mode("SEPARATE");
        assertThat(students(tokenLibre, "")).isEqualTo(sorted(a1, a2, b1, s0));
        assertThat(students(admin, "")).isEqualTo(sorted(a1, a2, b1, s0));
        assertThat(asTenant(() -> courseGroups.isRestricted(UUID.fromString(profeLibre), UUID.fromString(courseId)))).isFalse();
        assertThat(asTenant(() -> courseGroups.isRestricted(t.adminUserId(), UUID.fromString(courseId)))).isFalse();
        assertThat(visible(profeLibre, null)).isEqualTo(sorted(a1, a2, b1, s0));
    }

    @Test
    void theGroupFilterNarrowsAndNoGroupListsTheUnassigned() {
        mode("SEPARATE");
        assertThat(students(admin, "&group=" + groupB)).isEqualTo(sorted(b1));
        assertThat(students(admin, "&group=none")).isEqualTo(sorted(s0));
        assertThat(visible(t.adminUserId().toString(), UUID.fromString(groupB))).isEqualTo(sorted(b1));
        assertThat(visible(t.adminUserId().toString(), CourseGroups.NO_GROUP)).isEqualTo(sorted(s0));
        assertThat(api.get(admin, course() + "/participants?group=nope")).hasStatus(422);
    }

    @Test
    void filteringByAGroupSheCannotSeeReturnsNothing() {
        mode("SEPARATE");
        assertThat(rows(tokenA, "&group=" + groupB)).isEmpty();
        assertThat(students(tokenA, "&group=none")).isEmpty();      // sin paralelo: solo quedan docentes sin paralelo
        assertThat(rows(tokenA, "&group=" + UUID.randomUUID())).isEmpty();
        assertThat(visible(profeA, UUID.fromString(groupB))).isEmpty();
        assertThat(visible(profeA, CourseGroups.NO_GROUP)).isEmpty();
        assertThat(visible(profeA, UUID.randomUUID())).isEmpty();
        assertThat(api.get(tokenA, course() + "/participants?size=200&group=" + groupB)).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(0);
    }

    @Test
    void switchingTheModeBackAndForthKeepsMembershipsAndRestrictions() {
        mode("SEPARATE");
        List<String> before = students(tokenA, "");
        mode("NONE");
        assertThat(students(tokenA, "")).isEqualTo(sorted(a1, a2, b1, s0));
        mode("SEPARATE");
        assertThat(students(tokenA, "")).isEqualTo(before).isEqualTo(sorted(a1, a2));
        assertThat(visible(profeAB, null)).isEqualTo(sorted(a1, a2, b1));
    }

    @Test
    void participantsCarryTheirGroupsAndRespectTheRestriction() {
        mode("SEPARATE");
        var r = api.get(tokenA, course() + "/participants?size=200");
        assertThat(r).hasStatusOk();
        List<String> ids = rows(tokenA, "");
        // sus estudiantes y todos los docentes (decisión 2): admin no está matriculado, así que son 2 + 3
        assertThat(ids).containsExactlyInAnyOrder(a1, a2, profeA, profeAB, profeLibre);
        assertThat(TenantApi.json(r, "$.content[?(@.user.id=='%s')].groups[*].name".formatted(a1)).toString()).contains("A").doesNotContain("B");
        assertThat(TenantApi.json(r, "$.content[?(@.user.id=='%s')].groups[*].name".formatted(profeAB)).toString()).contains("A").doesNotContain("B");   // solo los que ella ve
        net.minidev.json.JSONArray none = TenantApi.json(r, "$.content[?(@.user.id=='%s')].groups[*]".formatted(profeLibre));
        assertThat(none).isEmpty();
    }

    @Test
    void aPersonWithTwoEnrolmentsShowsTheSameGroupOnBothRows() {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"C\",\"idNumber\":\"C-1\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"" + a1 + "\"]}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"}".formatted(cohort))).hasStatus(201);
        var r = api.get(admin, course() + "/participants?size=200");
        net.minidev.json.JSONArray rowsOfA1 = TenantApi.json(r, "$.content[?(@.user.id=='%s')]".formatted(a1));
        assertThat(rowsOfA1).hasSize(2);
        net.minidev.json.JSONArray names = TenantApi.json(r, "$.content[?(@.user.id=='%s')].groups[*].name".formatted(a1));
        assertThat(names).containsExactly("A", "A");
    }

    @Test
    void aCourseWithoutGroupsListsParticipantsExactlyAsBefore() {
        String plain = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FIS101\",\"fullName\":\"Curso FIS101\"}"), "$.id");
        assertThat(api.put(admin, "/api/tenant/courses/" + plain + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String teacher = api.createUser(admin, "profeplano");
        String student = api.createUser(admin, "alumnoplano");
        assertThat(api.post(admin, "/api/tenant/courses/" + plain + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"assistant\"}".formatted(teacher))).hasStatus(201);
        assertThat(api.post(admin, "/api/tenant/courses/" + plain + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(student))).hasStatus(201);
        String token = api.login("profeplano", "ClaveUser123");
        var r = api.get(token, "/api/tenant/courses/" + plain + "/participants");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        net.minidev.json.JSONArray groups = TenantApi.json(r, "$.content[*].groups[*]");
        assertThat(groups).isEmpty();
        assertThat(TenantApi.<net.minidev.json.JSONArray>json(r, "$.content[*].user.id")).containsExactlyInAnyOrder(teacher, student);
    }

    @Test
    void anyEnrolledPersonCanReadHerOwnGroups() {
        String tokenA1 = api.login("alumnoa1", "ClaveUser123");
        String tokenS0 = api.login("alumnos0", "ClaveUser123");
        assertThat(api.get(tokenA1, course() + "/groups/mine")).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("A");
        assertThat(api.get(tokenA1, course() + "/groups/mine")).bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(api.get(tokenS0, course() + "/groups/mine")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.get(tokenAB, course() + "/groups/mine")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(2);
        api.createUser(admin, "visita");
        assertThat(api.get(api.login("visita", "ClaveUser123"), course() + "/groups/mine")).hasStatus(404);
    }

    @Test
    void canSeeStudentAndSeesGroupAgreeWithTheLists() {
        UUID course = UUID.fromString(courseId);
        for (String mode : List.of("NONE", "VISIBLE", "SEPARATE")) {
            mode(mode);
            for (String viewer : List.of(profeA, profeAB, profeLibre, t.adminUserId().toString(), a1)) {
                List<String> list = visible(viewer, null);
                for (String student : List.of(a1, a2, b1, s0, profeA)) {
                    assertThat(asTenant(() -> courseGroups.canSeeStudent(UUID.fromString(viewer), course, UUID.fromString(student))))
                            .as("%s ve a %s en %s", viewer, student, mode).isEqualTo(list.contains(student));
                }
            }
        }
        mode("SEPARATE");
        assertThat(asTenant(() -> courseGroups.seesGroup(UUID.fromString(profeA), course, UUID.fromString(groupA)))).isTrue();
        assertThat(asTenant(() -> courseGroups.seesGroup(UUID.fromString(profeA), course, UUID.fromString(groupB)))).isFalse();
        assertThat(asTenant(() -> courseGroups.seesGroup(UUID.fromString(profeAB), course, UUID.fromString(groupB)))).isTrue();
        assertThat(asTenant(() -> courseGroups.seesGroup(UUID.fromString(profeLibre), course, UUID.fromString(groupB)))).isTrue();
        assertThat(asTenant(() -> courseGroups.seesGroup(t.adminUserId(), course, UUID.fromString(groupB)))).isTrue();
        assertThat(asTenant(() -> courseGroups.seesGroup(UUID.fromString(a1), course, UUID.fromString(groupA)))).isTrue();
        assertThat(asTenant(() -> courseGroups.seesGroup(UUID.fromString(a1), course, UUID.fromString(groupB)))).isFalse();
        assertThat(asTenant(() -> courseGroups.seesGroup(t.adminUserId(), course, UUID.randomUUID()))).isFalse();
    }

    /** La versión en bloque coincide, persona a persona, con {@code seesGroup} entre quienes tienen matrícula vigente. */
    @Test
    void enrolledWhoSeeAGroupAgreesWithSeesGroup() {
        UUID course = UUID.fromString(courseId);
        List<String> everyone = List.of(a1, a2, b1, s0, profeA, profeAB, profeLibre);
        for (String mode : List.of("NONE", "VISIBLE", "SEPARATE")) {
            mode(mode);
            for (String group : List.of(groupA, groupB)) {
                List<String> expected = everyone.stream()
                        .filter(u -> asTenant(() -> courseGroups.seesGroup(UUID.fromString(u), course, UUID.fromString(group)))).sorted().toList();
                List<String> actual = asTenant(() -> courseGroups.enrolledWhoSeeGroup(course, UUID.fromString(group))).stream()
                        .map(UUID::toString).sorted().toList();
                assertThat(actual).as("paralelo %s en %s", group, mode).isEqualTo(expected);
            }
        }
        mode("SEPARATE");
        assertThat(asTenant(() -> courseGroups.enrolledWhoSeeGroup(course, UUID.fromString(groupB))))
                .containsExactlyInAnyOrder(id(b1), id(profeAB), id(profeLibre));
    }

    @Test
    void enrolledWhoSeeAGroupSkipsTheSuspendedAndForeignSections() {
        UUID course = UUID.fromString(courseId);
        suspend(a2);
        assertThat(asTenant(() -> courseGroups.enrolledWhoSeeGroup(course, UUID.fromString(groupA)))).doesNotContain(id(a2)).contains(id(a1));
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FIS102\",\"fullName\":\"Curso FIS102\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + other + "/groups", "{\"name\":\"X\"}"), "$.id");
        assertThat(asTenant(() -> courseGroups.enrolledWhoSeeGroup(course, UUID.fromString(foreign)))).isEmpty();
    }

    // ================================================================== ronda de correcciones 1

    private String groupsUrl() { return course() + "/groups"; }
    private UUID id(String s) { return UUID.fromString(s); }

    /** Docente con edición (arquetipo EDITING_TEACHER, tiene group:manage) matriculado; en el paralelo dado si no es null. */
    private String editingTeacher(String login, String group) {
        String id = enrolled(login, "teacher");
        if (group != null) add(group, id);
        return id;
    }

    private int groupCount(String token) { return TenantApi.json(api.get(token, groupsUrl()), "$.length()"); }
    private int memberCount(String group) { return TenantApi.json(api.get(admin, groupsUrl() + "/" + group + "/members"), "$.length()"); }

    private String enrollmentIdOf(String userId) {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[?(@.user.id=='%s')].enrollmentId".formatted(userId));
        return ids.get(0).toString();
    }

    private void suspend(String userId) {
        assertThat(api.patch(admin, course() + "/enrollments/" + enrollmentIdOf(userId), "{\"suspended\":true}")).hasStatusOk();
    }

    @Test
    void aRestrictedAssistantCannotReadTheMembersOfAnotherSectionNorSeeItInTheList() {
        mode("SEPARATE");
        assertThat(api.get(tokenA, groupsUrl() + "/" + groupB + "/members")).hasStatus(404);
        assertThat(api.get(tokenA, groupsUrl() + "/" + groupA + "/members")).hasStatusOk();
        assertThat(api.get(tokenA, groupsUrl())).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(api.get(tokenA, groupsUrl())).bodyJson().extractingPath("$[0].name").isEqualTo("A");
    }

    @Test
    void sectionEndpointsShowEverythingToWhoeverIsNotRestricted() {
        mode("SEPARATE");
        assertThat(api.get(tokenAB, groupsUrl() + "/" + groupB + "/members")).hasStatusOk();
        assertThat(groupCount(tokenAB)).isEqualTo(2);
        assertThat(api.get(tokenLibre, groupsUrl() + "/" + groupB + "/members")).hasStatusOk();
        assertThat(groupCount(tokenLibre)).isEqualTo(2);
        assertThat(api.get(admin, groupsUrl() + "/" + groupB + "/members")).hasStatusOk();
        assertThat(groupCount(admin)).isEqualTo(2);
        mode("NONE");
        assertThat(api.get(tokenA, groupsUrl() + "/" + groupB + "/members")).hasStatusOk();
        assertThat(groupCount(tokenA)).isEqualTo(2);
    }

    @Test
    void aRestrictedTeacherCannotWriteOnSectionsNorLiftHerRestriction() {
        mode("SEPARATE");
        String ed = editingTeacher("profeed", groupA);
        String token = api.login("profeed", "ClaveUser123");
        int inA = memberCount(groupA), inB = memberCount(groupB);
        assertThat(api.post(token, groupsUrl(), "{\"name\":\"C\"}")).hasStatus(403);
        assertThat(api.patch(token, groupsUrl() + "/" + groupA, "{\"name\":\"Z\"}")).hasStatus(403);
        assertThat(api.delete(token, groupsUrl() + "/" + groupB)).hasStatus(403);
        assertThat(api.post(token, groupsUrl() + "/" + groupB + "/members", "{\"userIds\":[\"%s\"]}".formatted(ed))).hasStatus(403);
        assertThat(api.post(token, groupsUrl() + "/" + groupA + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatus(403);
        assertThat(api.delete(token, groupsUrl() + "/" + groupA + "/members/" + ed)).hasStatus(403);
        assertThat(groupCount(admin)).isEqualTo(2);
        assertThat(memberCount(groupA)).isEqualTo(inA);
        assertThat(memberCount(groupB)).isEqualTo(inB);
        assertThat(asTenant(() -> courseGroups.isRestricted(id(ed), id(courseId)))).isTrue();
    }

    @Test
    void theSameTeacherManagesInModeNoneAndAnUnassignedOneManagesInSeparate() {
        editingTeacher("profeed", groupA);
        String token = api.login("profeed", "ClaveUser123");
        assertThat(api.post(token, groupsUrl(), "{\"name\":\"C\"}")).hasStatus(201);      // modo NONE: no hay restricción
        mode("SEPARATE");
        editingTeacher("profeed2", null);
        String free = api.login("profeed2", "ClaveUser123");
        assertThat(api.post(free, groupsUrl(), "{\"name\":\"D\"}")).hasStatus(201);
        assertThat(api.post(free, groupsUrl() + "/" + groupB + "/members", "{\"userIds\":[\"%s\"]}".formatted(s0))).hasStatusOk();
        assertThat(api.delete(free, groupsUrl() + "/" + groupB + "/members/" + s0)).hasStatus(204);
    }

    @Test
    void groupsAccessTellsTheInterfaceWhetherSheCanManage() {
        mode("SEPARATE");
        editingTeacher("profeed", groupA);
        editingTeacher("profeed2", null);
        String url = groupsUrl() + "/access";
        assertThat(api.get(admin, url)).hasStatusOk().bodyJson().extractingPath("$.canManage").isEqualTo(true);
        assertThat(api.get(admin, url)).bodyJson().extractingPath("$.restricted").isEqualTo(false);
        String ed = api.login("profeed", "ClaveUser123");
        assertThat(api.get(ed, url)).hasStatusOk().bodyJson().extractingPath("$.canManage").isEqualTo(false);
        assertThat(api.get(ed, url)).bodyJson().extractingPath("$.restricted").isEqualTo(true);
        String free = api.login("profeed2", "ClaveUser123");
        assertThat(api.get(free, url)).bodyJson().extractingPath("$.canManage").isEqualTo(true);
        assertThat(api.get(free, url)).bodyJson().extractingPath("$.restricted").isEqualTo(false);
        assertThat(api.get(tokenLibre, url)).bodyJson().extractingPath("$.canManage").isEqualTo(false);      // asistente: sin group:manage
        assertThat(api.get(tokenLibre, url)).bodyJson().extractingPath("$.restricted").isEqualTo(false);
        assertThat(api.get(tokenA, url)).bodyJson().extractingPath("$.restricted").isEqualTo(true);
        assertThat(api.get(api.login("alumnoa1", "ClaveUser123"), url)).hasStatus(403);
    }

    // ---- guardas de la regla (I-3): pasan con el código de la Tarea 5; cada una nombra la línea que las rompería

    /** Rompe si se borra la exención {@code GROUP_ACCESS_ALL} de {@code CourseGroupQueries.restricted}. */
    @Test
    void groupAccessAllExemptsAnEnrolledAdminAssignedToASection() {
        mode("SEPARATE");
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"assistant\"}".formatted(t.adminUserId()))).hasStatus(201);
        add(groupA, t.adminUserId().toString());
        assertThat(asTenant(() -> courseGroups.isRestricted(t.adminUserId(), id(courseId)))).isFalse();
        assertThat(visible(t.adminUserId().toString(), null)).isEqualTo(sorted(a1, a2, b1, s0));
    }

    /** Rompe si se borra la condición de matrícula docente de {@code restricted}. */
    @Test
    void aStudentMemberOfASectionIsNotRestricted() {
        mode("SEPARATE");
        assertThat(asTenant(() -> courseGroups.isRestricted(id(a1), id(courseId)))).isFalse();
    }

    /** Rompe si se borra {@code e.effective} de {@code restricted}. */
    @Test
    void aSuspendedTeacherIsNotRestricted() {
        mode("SEPARATE");
        assertThat(asTenant(() -> courseGroups.isRestricted(id(profeA), id(courseId)))).isTrue();
        suspend(profeA);
        assertThat(asTenant(() -> courseGroups.isRestricted(id(profeA), id(courseId)))).isFalse();
    }

    /** Rompe si se quita {@code EDITING_TEACHER} de {@code rolesOf("EDITING_TEACHER", "TEACHER")} en {@code restricted}. */
    @Test
    void anEditingTeacherAssignedToASectionIsRestrictedLikeAnAssistant() {
        mode("SEPARATE");
        String ed = editingTeacher("profeed", groupA);
        String token = api.login("profeed", "ClaveUser123");
        assertThat(students(token, "")).isEqualTo(sorted(a1, a2));
        assertThat(visible(ed, null)).isEqualTo(sorted(a1, a2));
        assertThat(asTenant(() -> courseGroups.isRestricted(id(ed), id(courseId)))).isTrue();
    }

    /** Rompe si se borra {@code e.effective} de {@code students}. */
    @Test
    void aSuspendedStudentIsNotAmongTheVisibleStudents() {
        suspend(a1);
        assertThat(visible(t.adminUserId().toString(), null)).isEqualTo(sorted(a2, b1, s0));
    }

    /** Rompe si la restricción de {@code participants} se apoya en la matrícula vigente en vez de en la pertenencia. */
    @Test
    void aRestrictedTeacherStillSeesTheSuspendedStudentsOfHerOwnSectionOnly() {
        mode("SEPARATE");
        suspend(a1);
        suspend(b1);
        assertThat(students(tokenA, "")).isEqualTo(sorted(a1, a2));
    }

    /** Rompe si se borra la comprobación {@code inCourse} de {@code seesGroup}. */
    @Test
    void aSectionOfAnotherCourseIsNeitherSeenNorListed() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FIS101\",\"fullName\":\"Curso FIS101\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + other + "/groups", "{\"name\":\"X\"}"), "$.id");
        assertThat(asTenant(() -> courseGroups.seesGroup(t.adminUserId(), id(courseId), id(foreign)))).isFalse();
        assertThat(rows(admin, "&group=" + foreign)).isEmpty();
        assertThat(visible(t.adminUserId().toString(), id(foreign))).isEmpty();
    }

    /** Rompe si se borra la rama {@code enrol:view} de {@code CourseGroupService.mine} o la de matrícula vigente. */
    @Test
    void myGroupsAnswersToWhoCanViewEnrolmentsAndHidesTheCourseFromTheSuspended() {
        assertThat(api.get(admin, groupsUrl() + "/mine")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        suspend(s0);
        assertThat(api.get(api.login("alumnos0", "ClaveUser123"), groupsUrl() + "/mine")).hasStatus(404);
    }

    /** Regresión (M-4): en VISIBLE, con paralelos, una asistente asignada recibe las mismas filas y en el mismo orden que el admin. */
    @Test
    void inModeVisibleWithSectionsAnAssignedAssistantGetsEveryRowInTheSameOrder() {
        mode("VISIBLE");
        net.minidev.json.JSONArray expected = TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[*].enrollmentId");
        net.minidev.json.JSONArray got = TenantApi.json(api.get(tokenA, course() + "/participants?size=200"), "$.content[*].enrollmentId");
        assertThat(expected).hasSize(7);
        assertThat(got).containsExactlyElementsOf(expected);
    }

    // ================================================================== ronda de correcciones 2

    private String modeUrl() { return groupsUrl() + "/mode"; }
    private String modeOfCourse() { return TenantApi.json(api.get(admin, course()), "$.groupMode"); }

    @Test
    void aRestrictedTeacherCannotChangeTheModeByAnyRoute() {
        mode("SEPARATE");
        editingTeacher("profeed", groupA);
        String token = api.login("profeed", "ClaveUser123");
        assertThat(api.put(token, modeUrl(), "{\"mode\":\"VISIBLE\"}")).hasStatus(403);
        assertThat(modeOfCourse()).isEqualTo("SEPARATE");
        api.patch(token, course(), "{\"groupMode\":\"VISIBLE\"}");         // el PATCH del curso ya no toca el modo
        assertThat(modeOfCourse()).isEqualTo("SEPARATE");
    }

    @Test
    void anUnassignedTeacherAndTheAdminChangeTheModeButAnAssistantCannot() {
        mode("SEPARATE");
        editingTeacher("profeed2", null);
        String free = api.login("profeed2", "ClaveUser123");
        assertThat(api.put(free, modeUrl(), "{\"mode\":\"VISIBLE\"}")).hasStatusOk().bodyJson().extractingPath("$.mode").isEqualTo("VISIBLE");
        assertThat(modeOfCourse()).isEqualTo("VISIBLE");
        assertThat(api.put(admin, modeUrl(), "{\"mode\":\"NONE\"}")).hasStatusOk();
        assertThat(modeOfCourse()).isEqualTo("NONE");
        assertThat(api.put(tokenLibre, modeUrl(), "{\"mode\":\"SEPARATE\"}")).hasStatus(403);
        assertThat(api.put(admin, modeUrl(), "{\"mode\":\"X\"}")).hasStatus(422);
        assertThat(modeOfCourse()).isEqualTo("NONE");
    }

    @Test
    void aRestrictedViewerOnlyGetsTheSectionsSheSeesOnEachRow() {
        mode("SEPARATE");
        assertThat(TenantApi.json(api.get(tokenA, course() + "/participants?size=200"), "$.content[?(@.user.id=='%s')].groups[*].name".formatted(profeAB)).toString())
                .isEqualTo("[\"A\"]");
        assertThat(TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[?(@.user.id=='%s')].groups[*].name".formatted(profeAB)).toString())
                .isEqualTo("[\"A\",\"B\"]");
    }

    @Test
    void canSeePersonIgnoresTheEnrolmentStatusButKeepsTheSections() {
        mode("SEPARATE");
        var participants = api.get(admin, course() + "/participants?size=200");
        String enrolmentOfA1 = TenantApi.<List<String>>json(participants, "$.content[?(@.user.id=='%s')].enrollmentId".formatted(a1)).get(0);
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentOfA1, "{\"suspended\":true}")).hasStatusOk();
        UUID course = UUID.fromString(courseId);
        java.util.function.BiFunction<String, String, Boolean> sees = (viewer, person) ->
                asTenant(() -> courseGroups.canSeePerson(UUID.fromString(viewer), course, UUID.fromString(person)));
        assertThat(sees.apply(profeA, a1)).isTrue();      // suspendido, de su paralelo
        assertThat(sees.apply(profeA, a2)).isTrue();
        assertThat(sees.apply(profeA, b1)).isFalse();     // de otro paralelo
        assertThat(sees.apply(profeA, s0)).isFalse();     // sin paralelo
        for (String person : List.of(a1, b1, s0)) {
            assertThat(sees.apply(profeLibre, person)).isTrue();
            assertThat(asTenant(() -> courseGroups.canSeePerson(t.adminUserId(), course, UUID.fromString(person)))).isTrue();
        }
    }
}
