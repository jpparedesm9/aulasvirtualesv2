package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.internal.NotificationStore;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Avisos del foro contra el módulo de notificaciones real: filas de la campana por destinatario. */
class ForumNotifierTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired ForumNotifier notifier;
    @Autowired NotificationStore store;
    @Autowired Courses courses;

    TestFixtures.ProvisionedTenant t;
    CourseView course;
    UUID teacherId;
    UUID studentId;
    UUID topicId = UUID.randomUUID();

    @BeforeEach
    void seed() {
        t = fixtures.provision("fnt");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        UUID courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FN1\",\"fullName\":\"Foro N\"}"), "$.id"));
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(api, admin, courseId, teacherId, "teacher");
        enrol(api, admin, courseId, studentId, "student");
        course = TenantContext.runAs(t.tenantId(), () -> courses.find(courseId).orElseThrow());
    }

    private static void enrol(TenantApi api, String admin, UUID courseId, UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    private List<NotificationStore.Row> rows(UUID userId) {
        return TenantContext.runAs(t.tenantId(), () -> store.list(userId, 50, null, false));
    }

    @Test
    void announcementGoesToAllEnrolledExceptAuthor() {
        TenantContext.runAs(t.tenantId(), () -> notifier.announcement(course, null, teacherId, "Profe", topicId, "Examen"));

        assertThat(rows(teacherId)).isEmpty();
        List<NotificationStore.Row> student = rows(studentId);
        assertThat(student).hasSize(1);
        NotificationStore.Row row = student.get(0);
        assertThat(row.type()).isEqualTo("forum.announcement");
        assertThat(row.courseId()).isEqualTo(course.id());
        assertThat(row.actorId()).isEqualTo(teacherId);
        assertThat(row.params()).containsExactly("Profe", "Examen");
        assertThat(row.link()).isEqualTo("/courses/" + course.id() + "/community/" + topicId);
    }

    @Test
    void announcementReachesTeacherWhenStudentAuthors() {
        TenantContext.runAs(t.tenantId(), () -> notifier.announcement(course, null, studentId, "Alumna", topicId, "Duda"));

        assertThat(rows(teacherId)).hasSize(1);
        assertThat(rows(studentId)).isEmpty();
    }

    @Test
    void replyNotifiesRecipientButNotSelf() {
        TenantContext.runAs(t.tenantId(), () -> {
            notifier.reply(course, null, studentId, "Alumna", topicId, teacherId, "Duda");
            notifier.reply(course, null, studentId, "Alumna", topicId, studentId, "Duda");
        });

        assertThat(rows(teacherId)).singleElement().satisfies(r -> {
            assertThat(r.type()).isEqualTo("forum.reply");
            assertThat(r.params()).containsExactly("Alumna", "Duda");
            assertThat(r.link()).isEqualTo("/courses/" + course.id() + "/community/" + topicId);
        });
        assertThat(rows(studentId)).isEmpty();
    }

    @Test
    void replyDoesNotNotifySelf() {
        TenantContext.runAs(t.tenantId(), () -> notifier.reply(course, null, studentId, "Alumna", topicId, studentId, "Duda"));
        assertThat(rows(studentId)).isEmpty();
    }

    @Test
    void replyToDeletedAuthorIsSkipped() {
        TenantContext.runAs(t.tenantId(), () -> notifier.reply(course, null, studentId, "Alumna", topicId, null, "Duda"));
        assertThat(rows(teacherId)).isEmpty();
        assertThat(rows(studentId)).isEmpty();
    }

    @Test
    void moderatedNotifiesAuthorWithWhat() {
        TenantContext.runAs(t.tenantId(), () -> {
            notifier.moderated(course, null, teacherId, topicId, studentId, "Duda");
            notifier.moderated(course, null, teacherId, topicId, null, "Duda");
            notifier.moderated(course, null, teacherId, topicId, teacherId, "Duda");
        });

        assertThat(rows(studentId)).singleElement().satisfies(r -> {
            assertThat(r.type()).isEqualTo("forum.moderated");
            assertThat(r.params()).containsExactly("Duda");
        });
        assertThat(rows(teacherId)).isEmpty();
    }

    @Test
    void paramsAreClamped() {
        String longTitle = "T".repeat(300);
        String longName = "N".repeat(300);
        TenantContext.runAs(t.tenantId(), () -> notifier.announcement(course, null, teacherId, longName, topicId, longTitle));

        assertThat(rows(studentId)).singleElement().satisfies(r ->
                assertThat(r.params()).containsExactly("N".repeat(NotificationRequest.MAX_PARAM_LENGTH), "T".repeat(NotificationRequest.MAX_PARAM_LENGTH)));
    }

    @Test
    void orphanRowMissingDoesNotBreakNotices() {
        // espacio ACTIVITY sin fila forum_activity (no debería existir): se registra y se omite el aviso, sin romper la escritura
        SpaceView orphan = new SpaceView(UUID.randomUUID(), course.id(), SpaceView.Kind.ACTIVITY, true, false);
        TenantContext.runAs(t.tenantId(), () -> {
            notifier.reply(course, orphan, studentId, "Alumna", topicId, teacherId, "Duda");
            notifier.announcement(course, orphan, teacherId, "Profe", topicId, "Examen");
            notifier.moderated(course, orphan, teacherId, topicId, studentId, "Duda");
        });
        assertThat(rows(teacherId)).isEmpty();
        assertThat(rows(studentId)).isEmpty();
    }
}
