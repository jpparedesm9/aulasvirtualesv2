package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.forum.ForumActivityFixture;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicSummary;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * El motor del foro recibe el espacio (Task 3): las sobrecargas {@code (courseId, spaceId)} de {@link ForumAccess} validan que el
 * espacio es del curso (si no, 404, también entre instituciones por la RLS), los servicios trabajan solo dentro del espacio
 * resuelto y el muro conserva su comportamiento.
 */
class ForumSpaceScopingTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Materials materials;
    @Autowired ForumAccess access;
    @Autowired SpaceStore spaces;
    @Autowired Courses courses;
    @Autowired Permissions permissions;
    @Autowired Enrollments enrollments;
    @Autowired SpaceVisibility visibility;
    @Autowired ForumTopicService topicService;
    @Autowired ForumPostService postService;
    @Autowired ModerationService moderation;
    @Autowired ForumSearchService search;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    UUID courseId;
    UUID teacherId;
    UUID studentId;
    UUID activitySpaceId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("foro");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = course(api, admin, "FOR1");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(api, admin, courseId, teacherId, "teacher");
        enrol(api, admin, courseId, studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        activitySpaceId = new ForumActivityFixture(api, materials, dataSource, t.tenantId())
                .activitySpace(courseId, teacherId, teacher, "Debate 1");
    }

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    @Test
    void spaceOfAnotherCourseIs404() {
        UUID other = course(api, admin, "FOR2");
        enrol(api, admin, other, studentId, "student");
        // el espacio existe y la alumna puede ver ambos cursos, pero no es del curso de la ruta: 404, nunca 403
        assertThat(as(t.tenantId(), studentId, () -> access.requireView(courseId, activitySpaceId)).space().id())
                .isEqualTo(activitySpaceId);
        for (UUID user : List.of(studentId, t.adminUserId())) {
            assertCode(() -> as(t.tenantId(), user, () -> access.requireView(other, activitySpaceId)), ErrorCode.NOT_FOUND);
            assertCode(() -> as(t.tenantId(), user, () -> access.requireWrite(other, activitySpaceId)), ErrorCode.NOT_FOUND);
            assertCode(() -> as(t.tenantId(), user, () -> access.requireModerate(other, activitySpaceId)), ErrorCode.NOT_FOUND);
            assertCode(() -> as(t.tenantId(), user, () -> access.requireReopen(other, activitySpaceId)), ErrorCode.NOT_FOUND);
        }
        // tampoco sirve el muro de otro curso ni un id inexistente
        UUID otherWall = as(t.tenantId(), studentId, () -> access.requireView(other)).space().id();
        assertCode(() -> as(t.tenantId(), studentId, () -> access.requireView(courseId, otherWall)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), studentId, () -> access.requireView(courseId, UUID.randomUUID())), ErrorCode.NOT_FOUND);
        // y un servicio con el espacio cruzado tampoco llega a los datos
        assertCode(() -> as(t.tenantId(), studentId, () -> topicService.list(SpaceRef.of(other, activitySpaceId), null, null, null)),
                ErrorCode.NOT_FOUND);
    }

    @Test
    void spaceOfAnotherTenantIs404() {
        TestFixtures.ProvisionedTenant t2 = fixtures.provision("foro2");
        TenantApi api2 = new TenantApi(mvc, t2.host());
        String admin2 = api2.login(t2.adminEmail(), t2.adminPassword());
        UUID course2 = course(api2, admin2, "OTRO");
        // la administradora de la otra institución modera su curso, pero el espacio de esta institución no existe para ella (RLS)
        assertThat(as(t2.tenantId(), t2.adminUserId(), () -> access.requireModerate(course2)).canModerate()).isTrue();
        assertCode(() -> as(t2.tenantId(), t2.adminUserId(), () -> access.requireView(course2, activitySpaceId)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t2.tenantId(), t2.adminUserId(), () -> access.requireModerate(course2, activitySpaceId)),
                ErrorCode.NOT_FOUND);
        UUID wall1 = as(t.tenantId(), studentId, () -> access.requireView(courseId)).space().id();
        assertCode(() -> as(t2.tenantId(), t2.adminUserId(), () -> access.requireView(course2, wall1)), ErrorCode.NOT_FOUND);
        // el curso de otra institución con su propio espacio: tampoco (el curso ya no se resuelve)
        assertCode(() -> as(t2.tenantId(), t2.adminUserId(), () -> access.requireView(courseId, activitySpaceId)), ErrorCode.NOT_FOUND);
    }

    @Test
    void wallAndActivityTopicsDoNotMix() {
        SpaceRef wall = SpaceRef.wall(courseId);
        SpaceRef activity = SpaceRef.of(courseId, activitySpaceId);
        var inActivity = as(t.tenantId(), studentId,
                () -> topicService.create(activity, "GENERAL", "Tema de actividad", "Cuerpo zanahoria", List.of()));
        var inWall = as(t.tenantId(), studentId,
                () -> topicService.create(wall, "GENERAL", "Tema del muro", "Cuerpo berenjena", List.of()));
        UUID activityTopic = inActivity.topic().id();
        UUID wallTopic = inWall.topic().id();
        UUID activityRoot = inActivity.posts().getFirst().id();
        UUID wallRoot = inWall.posts().getFirst().id();

        assertThat(topicIds(wall)).containsExactly(wallTopic);
        assertThat(topicIds(activity)).containsExactly(activityTopic);
        // la versión por curso sigue siendo el muro
        assertThat(as(t.tenantId(), studentId, () -> topicService.list(courseId, null, null, null)).items())
                .extracting(TopicSummary::id).containsExactly(wallTopic);

        // ids cruzados ⇒ 404 en cada servicio
        assertCode(() -> as(t.tenantId(), studentId, () -> topicService.open(wall, activityTopic, null, null)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), studentId, () -> topicService.open(activity, wallTopic, null, null)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), studentId, () -> topicService.open(courseId, activityTopic, null, null)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), studentId, () -> topicService.reply(wall, activityTopic, activityRoot, "hola", List.of())),
                ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), studentId, () -> postService.edit(activity, wallRoot, "otro")), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), studentId, () -> postService.react(wall, activityRoot, "LIKE")), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), teacherId, () -> moderation.hide(wall, activityRoot)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(t.tenantId(), teacherId, () -> moderation.pin(activity, wallTopic, true)), ErrorCode.NOT_FOUND);

        // dentro de su espacio, todo funciona
        assertThat(as(t.tenantId(), studentId, () -> topicService.open(activity, activityTopic, null, null)).topic().id())
                .isEqualTo(activityTopic);
        assertThat(as(t.tenantId(), studentId, () -> topicService.reply(activity, activityTopic, activityRoot, "respuesta", List.of()))
                .depth()).isEqualTo(1);
        assertThat(as(t.tenantId(), teacherId, () -> moderation.pin(activity, activityTopic, true)).pinned()).isTrue();

        // la búsqueda tampoco cruza espacios
        assertThat(as(t.tenantId(), studentId, () -> search.search(wall, "zanahoria", null, null)).items()).isEmpty();
        assertThat(as(t.tenantId(), studentId, () -> search.search(activity, "zanahoria", null, null)).items()).hasSize(1);
        assertThat(as(t.tenantId(), studentId, () -> search.search(activity, "berenjena", null, null)).items()).isEmpty();
    }

    @Test
    void wallRoutesBehaveAsBefore() {
        // el tema creado en la actividad no se ve en las rutas del muro
        as(t.tenantId(), studentId, () -> topicService.create(SpaceRef.of(courseId, activitySpaceId), "GENERAL", "Solo actividad",
                "Cuerpo", List.of()));
        String student = api.login("alumna", "ClaveUser123");
        String forum = "/api/tenant/courses/" + courseId + "/forum";
        var created = api.post(student, forum + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"Duda del muro\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}");
        assertThat(created).hasStatus(201);
        String wallTopic = TenantApi.json(created, "$.topic.id");
        List<Object> titles = TenantApi.json(api.get(student, forum + "/topics"), "$.items[*].title");
        assertThat(titles).containsExactly("Duda del muro");
        assertThat(api.get(student, forum + "/topics/" + wallTopic)).hasStatusOk();
        assertThat(api.get(student, forum + "/space")).hasStatusOk();

        // la sobrecarga con el id del muro resuelve el mismo espacio que la de curso
        SpaceView byCourse = as(t.tenantId(), studentId, () -> access.requireView(courseId)).space();
        SpaceView byId = as(t.tenantId(), studentId, () -> access.requireView(courseId, byCourse.id())).space();
        assertThat(byCourse.kind()).isEqualTo(SpaceView.Kind.WALL);
        assertThat(byId).isEqualTo(byCourse);
        assertThat(as(t.tenantId(), studentId, () -> access.requireView(courseId, activitySpaceId)).space().kind())
                .isEqualTo(SpaceView.Kind.ACTIVITY);
    }

    @Test
    void requireViewWithSpaceKeepsReadOnlyRule() {
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
        ForumAccess ended = new ForumAccess(courses, permissions, enrollments, spaces, visibility,
                Clock.fixed(end.plus(1, ChronoUnit.HOURS), ZoneOffset.UTC));

        ForumAccess.Ctx ctx = as(t.tenantId(), studentId, () -> ended.requireView(courseId, activitySpaceId));
        assertThat(ctx.space().writable()).isFalse();
        assertCode(() -> as(t.tenantId(), studentId, () -> ended.requireWrite(courseId, activitySpaceId)), ErrorCode.FORUM_READ_ONLY);
        assertThat(as(t.tenantId(), teacherId, () -> ended.requireModerate(courseId, activitySpaceId)).canModerate()).isTrue();
        // y con el reloj real, el servicio rechaza la escritura en el espacio de actividad
        assertCode(() -> as(t.tenantId(), studentId, () -> topicService.create(SpaceRef.of(courseId, activitySpaceId), "GENERAL",
                "Tarde", "Cuerpo", List.of())), ErrorCode.FORUM_READ_ONLY);

        // reabrir ese espacio (forum:reopen) lo vuelve escribible sin tocar el muro
        as(t.tenantId(), t.adminUserId(), () -> {
            moderation.setReopened(SpaceRef.of(courseId, activitySpaceId), true);
            return null;
        });
        assertThat(as(t.tenantId(), studentId, () -> ended.requireWrite(courseId, activitySpaceId)).space().reopened()).isTrue();
        assertCode(() -> as(t.tenantId(), studentId, () -> ended.requireWrite(courseId)), ErrorCode.FORUM_READ_ONLY);
    }

    // ---- utilidades

    private List<UUID> topicIds(SpaceRef space) {
        return as(t.tenantId(), studentId, () -> topicService.list(space, null, null, null)).items().stream()
                .map(TopicSummary::id).toList();
    }

    private static UUID course(TenantApi api, String admin, String shortName) {
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(shortName, shortName));
        assertThat(r).hasStatus(201);
        return UUID.fromString(TenantApi.json(r, "$.id"));
    }

    private static void enrol(TenantApi api, String admin, UUID courseId, UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    private static <T> T as(UUID tenantId, UUID userId, Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(userId, tenantId, AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            return TenantContext.runAs(tenantId, action);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }
}
