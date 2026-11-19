package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Riesgo e (spec frente E §12): «Mis notas» de todos los cursos y la cuadrícula hacen un número fijo de sentencias SQL, sea cuál sea el
 * número de cursos o de filas. Cuenta las sentencias que prepara el hilo de la petición envolviendo el {@code DataSource}.
 */
@Import(GradebookQueryCountTest.Counting.class)
class GradebookQueryCountTest extends AbstractIntegrationTest {

    /** Sentencias preparadas o creadas por el hilo actual mientras se cuenta. */
    static final ThreadLocal<int[]> COUNTER = new ThreadLocal<>();

    @TestConfiguration
    static class Counting {
        @Bean
        static BeanPostProcessor countingDataSource() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof HikariDataSource h ? new CountingDataSource(h) : bean;
                }
            };
        }
    }

    static final class CountingDataSource extends DelegatingDataSource {
        CountingDataSource(DataSource target) { super(target); }

        @Override
        public Connection getConnection() throws SQLException { return counted(super.getConnection()); }

        @Override
        public Connection getConnection(String user, String password) throws SQLException { return counted(super.getConnection(user, password)); }

        private static Connection counted(Connection c) {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, m, args) -> {
                String n = m.getName();
                if ((n.equals("prepareStatement") || n.equals("createStatement") || n.equals("prepareCall")) && COUNTER.get() != null) COUNTER.get()[0]++;
                try {
                    return m.invoke(c, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, teacher, student, studentId, teacherId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gbcount");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        teacherId = api.createUser(admin, "profe");
        studentId = api.createUser(admin, "alumna");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
    }

    @Test
    void myGradesAcrossCoursesUsesAFixedNumberOfStatements() {
        course("C0");
        api.get(student, "/api/tenant/me/grades");                       // calienta cachés (permisos, roles, institución)
        int one = statements(() -> api.get(student, "/api/tenant/me/grades"), 1);
        for (int i = 1; i < 5; i++) course("C" + i);
        api.get(student, "/api/tenant/me/grades");
        int five = statements(() -> api.get(student, "/api/tenant/me/grades"), 5);
        assertThat(one).isBetween(1, 40);
        assertThat(five).isEqualTo(one);
    }

    @Test
    void theGridUsesAFixedNumberOfStatementsWhateverTheRows() {
        String courseId = course("G0");
        String grid = "/api/tenant/courses/" + courseId + "/gradebook";
        api.get(teacher, grid);
        int few = statements(() -> api.get(teacher, grid), -1);
        for (int i = 0; i < 6; i++) enrol(courseId, api.createUser(admin, "extra" + i), "student");
        api.get(teacher, grid);
        int more = statements(() -> api.get(teacher, grid), -1);
        assertThat(few).isBetween(1, 40);
        assertThat(more).isEqualTo(few);
    }

    /**
     * «Mis cursos» (auditoría de rendimiento del backend, punto 9): quitar los cursos ocultos no cuesta consultas por curso, tampoco
     * cuando los cursos cuelgan de una categoría (antes se leían todas las categorías y el permiso una vez por curso).
     */
    @Test
    void myCoursesUsesAFixedNumberOfStatementsWhateverTheCourses() {
        String category = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Área\"}"), "$.id");
        enrolledIn(category, "M0");
        api.get(student, "/api/tenant/me/courses");                      // calienta cachés (permisos, roles, institución)
        int one = statements(() -> api.get(student, "/api/tenant/me/courses"), 1);
        for (int i = 1; i < 5; i++) enrolledIn(category, "M" + i);
        api.get(student, "/api/tenant/me/courses");
        int five = statements(() -> api.get(student, "/api/tenant/me/courses"), 5);
        assertThat(one).isBetween(1, 40);
        assertThat(five).isEqualTo(one);
    }

    /** Curso dentro de la categoría con la alumna matriculada. */
    void enrolledIn(String categoryId, String shortName) {
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"categoryId\":\"%s\",\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(categoryId, shortName, shortName)), "$.id");
        enrol(courseId, studentId, "student");
    }

    /** Cuenta las sentencias de la petición; con {@code courses} ≥ 0 comprueba además cuántos cursos devolvió. */
    int statements(Supplier<MvcTestResult> call, int courses) {
        COUNTER.set(new int[1]);
        try {
            MvcTestResult r = call.get();
            assertThat(r).hasStatusOk();
            if (courses >= 0) assertThat(TenantApi.<List<Object>>json(r, "$")).hasSize(courses);
            return COUNTER.get()[0];
        } finally {
            COUNTER.remove();
        }
    }

    /** Curso con la alumna y la docente, una tarea calificada y un ítem manual publicado con nota. */
    String course(String shortName) {
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"" + shortName + "\",\"fullName\":\"Curso " + shortName + "\"}"),
                "$.id");
        enrol(courseId, teacherId, "teacher");
        enrol(courseId, studentId, "student");
        String base = "/api/tenant/courses/" + courseId;
        String section = TenantApi.json(api.post(teacher, base + "/sections", "{\"title\":\"Unidad\"}"), "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + section + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, base + "/assignments/sections/" + section, "{\"title\":\"Ensayo\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,"
                + "\"acceptText\":true,\"acceptLink\":false,\"maxPoints\":10,\"dueAt\":null}");
        assertThat(created).hasStatus(201);
        String task = TenantApi.json(created, "$.itemId");
        assertThat(api.put(teacher, "/api/tenant/items/" + task + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        assertThat(api.put(student, base + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        assertThat(api.put(teacher, base + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":7}")).hasStatusOk();
        var item = api.post(teacher, base + "/gradebook/structure/items", "{\"categoryId\":null,\"source\":\"MANUAL\",\"name\":\"Lección\",\"maxPoints\":10}");
        assertThat(item).hasStatus(201);
        String itemId = TenantApi.<List<String>>json(item, "$..items[?(@.name=='Lección')].id").get(0);
        assertThat(api.put(teacher, base + "/gradebook/structure/items/" + itemId + "/publication", "{\"published\":true}")).hasStatusOk();
        return courseId;
    }

    void enrol(String courseId, String userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role)))
                .hasStatus(201);
    }
}
