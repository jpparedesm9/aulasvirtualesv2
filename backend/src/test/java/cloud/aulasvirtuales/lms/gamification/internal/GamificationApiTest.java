package cloud.aulasvirtuales.lms.gamification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** API de insignias (spec §6, §9): las propias y la vista del docente; endpoints reales sobre el flujo real del foro. */
class GamificationApiTest extends GamificationTestSupport {

    private static final String ME = "/api/tenant/gamification/me/badges";

    private String students() { return "/api/tenant/courses/" + courseId + "/gamification/students"; }

    // ---------------------------------------------------------------- /me/badges

    @Test
    void meReturnsCatalogWithEarnedAndProgress() {
        for (int i = 0; i < 2; i++) topicOk(student, activity(inAMonth(), false), "A tiempo " + i);
        drain();

        var r = api.get(student, ME);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.items[*].code")).containsExactly("FIRST_PARTICIPATION", "ON_TIME_5", "ACCEPTED_ANSWER");
        assertThat(TenantApi.<Boolean>json(r, "$.items[0].earned")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.items[0].awardedAt")).isNotNull();
        assertThat(TenantApi.<Object>json(r, "$.items[0].progress")).isNull();
        assertThat(TenantApi.<Boolean>json(r, "$.items[1].earned")).isFalse();
        assertThat(TenantApi.<Object>json(r, "$.items[1].awardedAt")).isNull();
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.current")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.target")).isEqualTo(5);
        assertThat(TenantApi.<Boolean>json(r, "$.items[2].earned")).isFalse();
        assertThat(TenantApi.<Object>json(r, "$.items[2].progress")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.items[2].awardedAt")).isNull();
    }

    @Test
    void meWithNothingEarnedStillListsCatalogWithZeroProgress() {
        var r = api.get(student2, ME);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Boolean>>json(r, "$.items[*].earned")).containsExactly(false, false, false);
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.current")).isZero();
    }

    @Test
    void meNeverReturnsOthersBadges() {
        topicOk(student, activity(inAMonth(), false), "Mío");
        drain();

        var other = api.get(student2, ME);
        assertThat(other).hasStatusOk();
        assertThat(TenantApi.<List<Boolean>>json(other, "$.items[*].earned")).containsExactly(false, false, false);
        assertThat(TenantApi.<Integer>json(other, "$.items[1].progress.current")).isZero();
        // un parámetro no puede cambiar de persona
        var tampered = api.get(student2, ME + "?userId=" + studentId);
        assertThat(TenantApi.<List<Boolean>>json(tampered, "$.items[*].earned")).containsExactly(false, false, false);
    }

    @Test
    void progressCapsAtTarget() {
        for (int i = 0; i < 6; i++) topicOk(student, activity(inAMonth(), false), "A tiempo " + i);
        drain();

        var r = api.get(student, ME);
        assertThat(TenantApi.<Boolean>json(r, "$.items[1].earned")).isTrue();
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.current")).isEqualTo(5);
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.target")).isEqualTo(5);
    }

    // ---------------------------------------------------------------- vista del docente

    @Test
    void studentsViewRequiresModerateOrCourseUpdate() {
        var denied = api.get(student, students());
        assertThat(denied).hasStatus(403);
        assertThat(TenantApi.body(denied)).doesNotContain("items").doesNotContain(studentId.toString()).doesNotContain(student2Id.toString());
        assertThat(api.get(teacher, students())).hasStatusOk();
        assertThat(api.get(admin, students())).hasStatusOk();
    }

    @Test
    void studentsViewOfOtherTenantCourseIs404() {
        TestFixtures.ProvisionedTenant other = provision("gamifb");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, students())).hasStatus(404);
        assertThat(api.get(teacher, "/api/tenant/courses/" + UUID.randomUUID() + "/gamification/students")).hasStatus(404);
    }

    @Test
    void studentsViewListsOnlyEnrolledStudentsOfThatCourse() {
        topicOk(student, activity(inAMonth(), false), "Mío");
        // un alumno de otro curso con insignia no aparece
        UUID outsider = UUID.fromString(api.createUser(admin, "afuera"));
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"GAM2\",\"fullName\":\"Otro\"}"), "$.id");
        enrol(api, admin, otherCourse, outsider, "student");
        drain();

        var r = api.get(teacher, students());
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.items[*].userId")).containsExactlyInAnyOrder(studentId.toString(), student2Id.toString());
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.userId=='" + studentId + "')].badges[*]")).containsExactly("FIRST_PARTICIPATION");
        assertThat(TenantApi.<List<Object>>json(r, "$.items[?(@.userId=='" + student2Id + "')].badges[*]")).isEmpty();
    }

    @Test
    void studentsViewContainsNoEmails() {
        var r = api.get(teacher, students());
        assertThat(TenantApi.body(r)).doesNotContain("@").doesNotContain("email");
        assertThat(TenantApi.<Map<String, Object>>json(r, "$.items[0]")).containsOnlyKeys("userId", "badges");
    }

    @Test
    void studentsViewIsStablyOrdered() {
        var first = TenantApi.<List<String>>json(api.get(teacher, students()), "$.items[*].userId");
        var second = TenantApi.<List<String>>json(api.get(teacher, students()), "$.items[*].userId");
        List<String> sorted = new ArrayList<>(first);
        sorted.sort(Comparator.naturalOrder());
        assertThat(first).isEqualTo(second).isEqualTo(sorted);
    }

    @Test
    void teacherOrModeratorOfAnotherCourseGets403() {
        topicOk(student, activity(inAMonth(), false), "Mío");
        drain();
        UUID otherTeacher = UUID.fromString(api.createUser(admin, "profe2"));
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"GAM3\",\"fullName\":\"Ajeno\"}"), "$.id");
        enrol(api, admin, otherCourse, otherTeacher, "teacher");
        String otherToken = api.login("profe2", "ClaveUser123");

        // es docente (con forum:moderate y course:update) SOLO en el otro curso
        assertThat(api.get(otherToken, "/api/tenant/courses/" + otherCourse + "/gamification/students")).hasStatusOk();
        var r = api.get(otherToken, students());
        assertThat(r).hasStatus(403);
        assertThat(TenantApi.body(r)).doesNotContain("items").doesNotContain(studentId.toString()).doesNotContain("FIRST_PARTICIPATION");
    }

    @Test
    void nonEnrolledUserWithCourseUpdateOnlyIsAllowed() {
        // rol con course:update (y SIN forum:moderate) asignado en el curso a quien no está matriculado
        UUID editor = UUID.fromString(api.createUser(admin, "editor"));
        UUID plain = UUID.fromString(api.createUser(admin, "sinpermiso"));
        tenantSql(j -> {
            UUID role = UUID.randomUUID();
            j.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'gamif_editor', 'Editor')", role, t.tenantId());
            j.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, 'course:update', node_id, 1 FROM course WHERE id = ?::uuid", t.tenantId(), role, courseId);
            return j.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, node_id FROM course WHERE id = ?::uuid", t.tenantId(), editor, role, courseId);
        });
        assertThat(this.<Long>tenantSql(j -> j.queryForObject("SELECT count(*) FROM enrollment WHERE user_id = ?", Long.class, editor))).isZero();

        var ok = api.get(api.login("editor", "ClaveUser123"), students());
        assertThat(ok).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(ok, "$.items[*].userId")).containsExactlyInAnyOrder(studentId.toString(), student2Id.toString());
        // sin matrícula y sin ninguna de las dos capabilities: 403 (no 404)
        var denied = api.get(api.login("sinpermiso", "ClaveUser123"), students());
        assertThat(denied).hasStatus(403);
        assertThat(TenantApi.body(denied)).doesNotContain("items");
    }

    @Test
    void studentsWindowIsOrderedByIdTextAndTruncatedAtTheCap() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < BadgeService.MAX_STUDENTS + 1; i++) ids.add(UUID.randomUUID());
        List<UUID> window = BadgeService.window(ids);

        List<String> expected = ids.stream().map(UUID::toString).sorted().toList();
        assertThat(window).hasSize(BadgeService.MAX_STUDENTS);
        assertThat(window.stream().map(UUID::toString).toList()).isEqualTo(expected.subList(0, BadgeService.MAX_STUDENTS));
    }

    // ---------------------------------------------------------------- autenticación

    @Test
    void unauthenticatedIs401() {
        assertThat(mvc.get().uri(ME).header("Host", t.host()).exchange()).hasStatus(401);
        assertThat(mvc.get().uri(students()).header("Host", t.host()).exchange()).hasStatus(401);
    }

    // ---------------------------------------------------------------- por paralelo

    private List<String> listedBadges(String token) {
        var r = api.get(token, students());
        assertThat(r).hasStatusOk();
        return TenantApi.<List<String>>json(r, "$.items[*].userId").stream().sorted().toList();
    }

    @Test
    void badgesListOnlyVisibleStudents() {
        String course = "/api/tenant/courses/" + courseId;
        UUID b1 = UUID.fromString(api.createUser(admin, "alumnob1"));
        enrol(api, admin, courseId, b1, "student");
        UUID profeAId = UUID.fromString(api.createUser(admin, "profea"));
        enrol(api, admin, courseId, profeAId, "assistant");
        String profeA = api.login("profea", "ClaveUser123");
        String a = TenantApi.json(api.post(admin, course + "/groups", "{\"name\":\"A\"}"), "$.id");
        String b = TenantApi.json(api.post(admin, course + "/groups", "{\"name\":\"B\"}"), "$.id");
        assertThat(api.post(admin, course + "/groups/" + a + "/members",
                "{\"userIds\":[\"%s\",\"%s\"]}".formatted(studentId, profeAId))).hasStatusOk();
        assertThat(api.post(admin, course + "/groups/" + b + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatusOk();

        // sin SEPARATE nadie está restringido: igual que antes
        List<String> everyone = List.of(studentId.toString(), student2Id.toString(), b1.toString()).stream().sorted().toList();
        assertThat(listedBadges(profeA)).isEqualTo(everyone);

        assertThat(api.put(admin, course + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        assertThat(listedBadges(profeA)).containsExactly(studentId.toString());
        assertThat(listedBadges(teacher)).isEqualTo(everyone);
        assertThat(listedBadges(admin)).isEqualTo(everyone);
    }
}
