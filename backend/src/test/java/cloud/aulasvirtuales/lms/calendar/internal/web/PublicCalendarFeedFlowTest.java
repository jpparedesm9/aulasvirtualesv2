package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El feed público del calendario: lo que ve el dueño del token, en su ventana y con su tope; 404 para cualquier token que no sirva; límite
 * por IP; y el token nunca en los logs. Las peticiones al feed llegan como desde el BFF (token de proxy y una IP por petición, salvo en la
 * prueba del límite), así el cupo de 3 por minuto de esta clase solo lo agota esa prueba.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "app.rate-limit.calendar-feed-per-minute=3")
class PublicCalendarFeedFlowTest extends AbstractIntegrationTest {
    static final String FEED = "/api/tenant/calendar/feed";
    static final Instant NOW = Instant.parse("2026-10-15T12:00:00Z");
    static final String EVENT = """
            {"title":"%s","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"%s}""";
    /** IPs distintas por petición (entre pruebas también): el contador del límite es por IP y minuto. */
    static final AtomicInteger IPS = new AtomicInteger();

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t, other; TenantApi api;
    String admin, teacher, student, student2, courseId, night;
    UUID teacherId, studentId, student2Id;

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(NOW);
        t = fixtures.provision("pfeed");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PF1\",\"fullName\":\"Feed 1\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        night = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Turno noche\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + night + "/members", "{\"userIds\":[\"%s\"]}".formatted(studentId))).hasStatusOk();
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno", "ClaveUser123");
    }

    @AfterEach
    void cleanUp() {
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
        if (other != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", other.tenantId()));
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try { work.accept(new JdbcTemplate(ds)); } finally { ds.destroy(); }
    }

    private String enrol(UUID userId, String roleCode) {
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    private String createInCourse(String title, String extra) {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT.formatted(title, extra));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private static String cohort(String id) { return ",\"audience\":{\"cohortId\":\"%s\"}".formatted(id); }

    /** Genera (o rota) el enlace de {@code user} y devuelve la ruta del feed ({@code /api/public/calendar/feed/<token>.ics}). */
    private String subscribe(String user) {
        var r = api.post(user, FEED, "");
        assertThat(r).hasStatus(201);
        String url = TenantApi.json(r, "$.url");
        return url.substring(("https://" + t.host()).length());
    }

    private static String token(String path) {
        return path.substring("/api/public/calendar/feed/".length(), path.length() - ".ics".length());
    }

    private static String nextIp() {
        int n = IPS.incrementAndGet();
        return "10.77." + (n / 250) + "." + (n % 250 + 1);
    }

    /** GET del feed como lo hace el BFF: sin cookies ni sesión, con el host de la institución, el token de proxy y la IP del cliente. */
    private MvcTestResult fetch(String host, String path, String ip) {
        return mvc.get().uri(path).header("Host", host).header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token"))
                .header("X-Forwarded-For", ip).exchange();
    }

    private MvcTestResult fetch(String path) { return fetch(t.host(), path, nextIp()); }

    private static String body(MvcTestResult r) { return TenantApi.body(r); }

    /** Inserta un evento de institución que empieza en {@code at} (superusuario: fuera de las reglas de creación, para fijar la ventana). */
    private void institutionEvent(JdbcTemplate j, String title, Instant at) {
        j.update("""
                INSERT INTO event (tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_address, created_by)
                VALUES (?, ?, ?, 60, 'UTC', 'IN_PERSON', 'Aula', ?)""", t.tenantId(), title, Timestamp.from(at), t.adminUserId());
    }

    @Test
    void feedHasWhatTheUserSees() {
        createInCourse("Clase del curso", "");
        createInCourse("Clase de la cohorte", cohort(night));
        assertThat(api.post(admin, "/api/tenant/events", EVENT.formatted("Acto general", "").replace("T15:00", "T17:00"))).hasStatus(201);
        publishedAssignment("2026-11-06T04:59:00Z");

        var r = fetch(subscribe(student));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getContentType()).startsWith("text/calendar");
        assertThat(r).headers().hasValue("Cache-Control", "private, max-age=900");
        assertThat(r.getResponse().getHeaders("Set-Cookie")).isEmpty();
        assertThat(body(r)).startsWith("BEGIN:VCALENDAR\r\n").contains("X-WR-CALNAME:Instituto " + t.slug() + "\r\n")
                .contains("SUMMARY:Clase del curso\r\n", "SUMMARY:Clase de la cohorte\r\n", "SUMMARY:Acto general\r\n")
                .doesNotContain("Ensayo").doesNotContain("ASSIGNMENT");

        var r2 = fetch(subscribe(student2));
        assertThat(r2).hasStatusOk();
        assertThat(body(r2)).contains("SUMMARY:Clase del curso\r\n", "SUMMARY:Acto general\r\n")
                .doesNotContain("Clase de la cohorte").doesNotContain("Ensayo");
    }

    @Test
    void windowIsThirtyDaysBackAndOneEightyAhead() {
        superuser(j -> {
            institutionEvent(j, "w-31", NOW.minus(Duration.ofDays(31)));
            institutionEvent(j, "w-29", NOW.minus(Duration.ofDays(29)));
            institutionEvent(j, "w+179", NOW.plus(Duration.ofDays(179)));
            institutionEvent(j, "w+181", NOW.plus(Duration.ofDays(181)));
        });
        String ics = body(fetch(subscribe(student)));
        assertThat(ics).contains("SUMMARY:w-29\r\n", "SUMMARY:w+179\r\n").doesNotContain("w-31").doesNotContain("w+181");
        assertThat(ics.split("BEGIN:VEVENT", -1)).hasSize(3);
    }

    @Test
    void atMostFiveHundredPreferringUpcoming() {
        superuser(j -> {
            for (int i = 1; i <= 30; i++) institutionEvent(j, "pasado-" + i, NOW.minus(Duration.ofHours(20L * i)));
            for (int i = 1; i <= 480; i++) institutionEvent(j, "futuro-" + i, NOW.plus(Duration.ofHours(8L * i)));
        });
        String ics = body(fetch(subscribe(student)));
        List<String> lines = Arrays.asList(ics.split("\r\n"));
        assertThat(lines).filteredOn(l -> l.equals("BEGIN:VEVENT")).hasSize(500);
        assertThat(lines).filteredOn(l -> l.startsWith("SUMMARY:futuro-")).hasSize(480);
        // Los 20 pasados que caben son los más recientes.
        assertThat(lines).filteredOn(l -> l.startsWith("SUMMARY:pasado-")).hasSize(20).contains("SUMMARY:pasado-1", "SUMMARY:pasado-20")
                .doesNotContain("SUMMARY:pasado-21");
        List<String> starts = lines.stream().filter(l -> l.startsWith("DTSTART:")).toList();
        assertThat(starts).isSorted();
    }

    @Test
    void rotatedRevokedSuspendedAndForeignTokensAre404() {
        String first = subscribe(student);
        assertThat(fetch(first)).hasStatusOk();
        String second = subscribe(student);
        assertThat(fetch(first)).hasStatus(404);
        assertThat(fetch(second)).hasStatusOk();

        assertThat(api.delete(student, FEED)).hasStatus(204);
        assertThat(fetch(second)).hasStatus(404);

        String third = subscribe(student);
        assertThat(fetch(third)).hasStatusOk();
        other = fixtures.provision("pfeedb");
        assertThat(fetch(other.host(), third, nextIp())).hasStatus(404);

        assertThat(api.patch(admin, "/api/tenant/users/" + studentId, "{\"status\":\"SUSPENDED\"}")).hasStatusOk();
        var gone = fetch(third);
        assertThat(gone).hasStatus(404);
        assertThat(body(gone)).doesNotContain(token(third));
        assertThat(fetch(first)).hasStatus(404);
    }

    @Test
    void membershipChangesShowOnNextRefresh() {
        createInCourse("Clase de la cohorte", cohort(night));
        String path = subscribe(student);
        assertThat(body(fetch(path))).contains("SUMMARY:Clase de la cohorte\r\n");

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + night + "/members/" + studentId)).hasStatus2xxSuccessful();
        var r = fetch(path);
        assertThat(r).hasStatusOk();
        assertThat(body(r)).doesNotContain("Clase de la cohorte");
    }

    @Test
    void malformedTokensAre404() {
        String path = subscribe(student);
        String token = token(path);
        String prefix = "/api/public/calendar/feed/";
        String swapped = token.chars().mapToObj(c -> Character.isUpperCase(c) ? String.valueOf((char) Character.toLowerCase(c))
                : String.valueOf((char) Character.toUpperCase(c))).reduce("", String::concat);
        for (String bad : List.of(prefix + token, prefix + token.substring(1) + ".ics", prefix + "+" + token.substring(1) + ".ics",
                prefix + swapped + ".ics", prefix + token + ".ICS", prefix + token + ".ics.ics")) {
            var r = fetch(bad);
            assertThat(r).as(bad).hasStatus(404);
            assertThat(body(r)).doesNotContain(token.substring(1));
        }
        assertThat(fetch(path)).hasStatusOk();
    }

    @Test
    void rateLimitedPerIp() {
        String path = subscribe(student);
        String ip = nextIp();
        for (int i = 0; i < 3; i++) assertThat(fetch(t.host(), path, ip)).hasStatusOk();
        assertThat(fetch(t.host(), path, ip)).hasStatus(429);
        assertThat(fetch(t.host(), path, nextIp())).hasStatusOk();
    }

    @Test
    void lastUsedAtIsTouched() {
        String path = subscribe(student);
        assertThat(TenantApi.<Object>json(api.get(student, FEED), "$.lastUsedAt")).isNull();
        assertThat(fetch(path)).hasStatusOk();
        assertThat(TenantApi.<Object>json(api.get(student, FEED), "$.lastUsedAt")).isNotNull();
    }

    @Test
    void tokenNeverLogged(CapturedOutput output) {
        String old = subscribe(student);
        String current = subscribe(student);
        String malformed = old.replace(".ics", "x.ics");
        assertThat(fetch(current)).hasStatusOk();
        assertThat(fetch(old)).hasStatus(404);
        assertThat(fetch(malformed)).hasStatus(404);
        assertThat(output.getAll()).doesNotContain(token(old)).doesNotContain(token(current));
    }

    @Test
    void rotatingTwiceLeavesOnlyTheLastLinkWorking() {
        String a = subscribe(student);
        String b = subscribe(student);
        String c = subscribe(student);
        assertThat(fetch(a)).hasStatus(404);
        assertThat(fetch(b)).hasStatus(404);
        assertThat(fetch(c)).hasStatusOk();
    }

    @Test
    void pendingOwnerTokenIs404() {
        String path = subscribe(student);
        assertThat(fetch(path)).hasStatusOk();
        superuser(j -> j.update("UPDATE app_user SET status = 'PENDING' WHERE id = ? AND tenant_id = ?", studentId, t.tenantId()));
        var gone = fetch(path);
        assertThat(gone).hasStatus(404);
        assertThat(body(gone)).doesNotContain(token(path));
    }

    @Test
    void losingTheCourseEnrolmentDropsItsEventsOnNextRefresh() {
        createInCourse("Clase del curso", "");
        UUID leaverId = UUID.fromString(api.createUser(admin, "egresada"));
        String enrollmentId = enrol(leaverId, "student");
        String path = subscribe(api.login("egresada", "ClaveUser123"));
        assertThat(body(fetch(path))).contains("SUMMARY:Clase del curso\r\n");

        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId)).hasStatus(204);
        var r = fetch(path);
        assertThat(r).hasStatusOk();
        assertThat(body(r)).doesNotContain("Clase del curso");
    }

    /** Sección y tarea publicadas con la fecha de entrega dada (como CalendarQueryFlowTest). */
    private void publishedAssignment(String dueAt) {
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(s).hasStatus(201);
        String sectionId = TenantApi.json(s, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var a = api.post(teacher, "/api/tenant/courses/" + courseId + "/assignments/sections/" + sectionId, """
                {"title":"Ensayo","instructions":"Escribe un ensayo.","acceptFiles":true,"acceptText":true,"acceptLink":true,
                 "maxPoints":10,"dueAt":"%s"}""".formatted(dueAt));
        assertThat(a).hasStatus(201);
        String itemId = TenantApi.json(a, "$.itemId");
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }
}
