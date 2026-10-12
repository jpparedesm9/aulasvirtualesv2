package cloud.aulasvirtuales.lms.gamification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Institución con un curso, una docente (rol teacher) y dos alumnas (student), como {@code ForumFlowSupport}, más utilidades para
 * leer las insignias, las marcas y los avisos con el rol de la aplicación (RLS) o con el superusuario (todas las instituciones).
 * Sin configuración extra: comparte el contexto de Spring de {@link AbstractIntegrationTest}.
 */
abstract class GamificationTestSupport extends AbstractIntegrationTest {

    static final String BADGE_EARNED = BadgeAwarding.BADGE_EARNED;

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @Autowired BadgeDispatcher dispatcher;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    String student;
    String student2;
    String courseId;
    UUID teacherId;
    UUID studentId;
    UUID student2Id;

    @BeforeEach
    void seedCourse() {
        dropFailingTrigger();   // se autorrepara si una ejecución anterior murió con el disparador puesto
        t = provision("gamif");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"GAM1\",\"fullName\":\"Gamificación 1\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno2"));
        enrol(api, admin, courseId, teacherId, "teacher");
        enrol(api, admin, courseId, studentId, "student");
        enrol(api, admin, courseId, student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno2", "ClaveUser123");
    }

    /** Instituciones creadas por la prueba; se borran al terminar (en cascada) porque las pruebas de migración cuentan filas globales. */
    final List<UUID> tenants = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        drain();
        dropFailingTrigger();
        for (UUID id : tenants) superuser("DELETE FROM tenant WHERE id = '" + id + "'");
    }

    TestFixtures.ProvisionedTenant provision(String prefix) {
        TestFixtures.ProvisionedTenant p = fixtures.provision(prefix);
        tenants.add(p.tenantId());
        return p;
    }

    static void enrol(TenantApi api, String admin, String courseId, UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    UUID course() { return UUID.fromString(courseId); }

    String forum() { return "/api/tenant/courses/" + courseId + "/forum"; }

    String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    static String inAMonth() { return "\"" + Instant.now().plus(Duration.ofDays(30)) + "\""; }

    /** Actividad publicada (sección e ítem) creada por la docente; {@code dueAtJson} es {@code null} o una fecha JSON. Devuelve su espacio. */
    String activity(String dueAtJson, boolean acceptAnswers) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Debate\",\"prompt\":\"Consigna\",\"policy\":\"OPEN\",\"acceptAnswers\":%s,\"dueAt\":%s}"
                        .formatted(sectionId, acceptAnswers, dueAtJson));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    String itemOf(String spaceId) {
        return tenantSql(j -> j.queryForObject("SELECT item_id::text FROM forum_activity WHERE space_id = ?::uuid", String.class, spaceId));
    }

    MvcTestResult topicIn(String token, String sp, String title) {
        return api.post(token, space(sp) + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"%s\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}".formatted(title));
    }

    /** Crea un tema en la actividad (201) y devuelve su id. */
    String topicOk(String token, String sp, String title) {
        var r = topicIn(token, sp, title);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    MvcTestResult replyIn(String token, String sp, String topic, String parent) {
        return api.post(token, space(sp) + "/topics/" + topic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Respuesta\",\"attachmentIds\":[]}".formatted(parent));
    }

    String replyOk(String token, String sp, String topic) {
        var r = replyIn(token, sp, topic, rootOf(sp, topic));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String rootOf(String sp, String topic) {
        return TenantApi.json(api.get(teacher, space(sp) + "/topics/" + topic), "$.posts[0].id");
    }

    MvcTestResult accept(String token, String sp, String topic, String postId) {
        return api.put(token, space(sp) + "/topics/" + topic + "/accepted", "{\"postId\":\"%s\"}".formatted(postId));
    }

    /**
     * Espera a que la cola de otorgamientos quede vacía: tras el commit del foro la concesión corre en {@link BadgeDispatcher}, así
     * que las lecturas de insignias, marcas y avisos esperan primero (sin dormir).
     */
    void drain() {
        try {
            assertThat(dispatcher.awaitIdle(Duration.ofSeconds(30))).as("cola de insignias vacía").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Códigos de insignia del usuario en la institución de prueba (RLS), ordenados; espera antes a la cola. */
    List<String> badges(UUID userId) {
        drain();
        return rawBadges(userId);
    }

    /** Como {@link #badges} pero sin esperar a la cola. */
    List<String> rawBadges(UUID userId) {
        return tenantSql(j -> j.queryForList("SELECT badge_code FROM badge_award WHERE user_id = ? ORDER BY badge_code", String.class, userId));
    }

    /** Marcas {@code space_id:on_time} del usuario (RLS). */
    List<String> marks(UUID userId) {
        drain();
        return tenantSql(j -> j.queryForList("SELECT space_id::text || ':' || on_time FROM activity_mark WHERE user_id = ? ORDER BY space_id",
                String.class, userId));
    }

    /** Parámetros (JSON) de los avisos de insignia del usuario, del más antiguo al más reciente (RLS). */
    List<String> badgeNotices(UUID userId) {
        drain();
        return tenantSql(j -> j.queryForList("SELECT params::text FROM notification WHERE user_id = ? AND type = ? ORDER BY created_at, id",
                String.class, userId, BADGE_EARNED));
    }

    /** SQL con el rol de la aplicación y la institución de prueba fijada (respeta la RLS). */
    <T> T tenantSql(Function<JdbcTemplate, T> work) { return tenantSql(t.tenantId(), work); }

    <T> T tenantSql(UUID tenantId, Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
            return work.apply(jdbc);
        });
    }

    /** Consulta con el superusuario (sin RLS: ve todas las instituciones). */
    List<String> superuserList(String sql, Object... args) {
        try (Connection c = superuserConnection(); var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            List<String> out = new ArrayList<>();
            try (var rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    void superuser(String... statements) {
        try (Connection c = superuserConnection(); Statement s = c.createStatement()) {
            for (String sql : statements) s.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    Connection superuserConnection() throws SQLException {
        return DriverManager.getConnection(env.getProperty("spring.flyway.url"), env.getProperty("spring.flyway.user"),
                env.getProperty("spring.flyway.password"));
    }

    /** Fallo real dentro de la transacción del otorgamiento: insertar el aviso de insignia lanza una excepción en la base de datos. */
    void failBadgeNotices() {
        superuser("""
                CREATE FUNCTION gamif_fail_notice() RETURNS trigger LANGUAGE plpgsql AS $f$
                BEGIN
                  IF NEW.type = 'gamification.badge-earned' THEN RAISE EXCEPTION 'aviso de insignia rechazado (prueba)'; END IF;
                  RETURN NEW;
                END $f$""",
                "CREATE TRIGGER gamif_fail_notice BEFORE INSERT ON notification FOR EACH ROW EXECUTE FUNCTION gamif_fail_notice()");
    }

    void dropFailingTrigger() {
        superuser("DROP TRIGGER IF EXISTS gamif_fail_notice ON notification", "DROP FUNCTION IF EXISTS gamif_fail_notice()");
    }
}
