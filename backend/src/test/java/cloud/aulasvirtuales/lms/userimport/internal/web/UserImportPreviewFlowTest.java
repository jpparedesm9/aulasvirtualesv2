package cloud.aulasvirtuales.lms.userimport.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Vista previa de la carga masiva ({@code POST /api/tenant/user-imports/preview}): por fila, lo que pasaría (cuenta nueva, existente o
 * error con su motivo), con el mismo validador que usará la carga; agrupa por correo, deriva usuarios sin choques, resuelve referencias,
 * comprueba los permisos de quien la pide y dice si las cuentas nuevas caben en el plan. No escribe nada.
 */
class UserImportPreviewFlowTest extends AbstractIntegrationTest {

    private static final String PREVIEW = "/api/tenant/user-imports/preview";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Permissions permissions;
    @Autowired RecordingEmailSender mails;
    @Autowired MessageSource messages;
    /** Los cupos libres del plan (la imposición del plan está apagada en las pruebas): sin respuesta fijada, sin tope. */
    @MockitoBean UserSlotGuard slots;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String mat;

    @BeforeEach
    void seed() {
        t = fixtures.provision("prev");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        mat = createCourse("MAT101", "M-2026");
        mails.clear();
    }

    // ================================================================== ayudas

    private String createCourse(String shortName, String idNumber) {
        String body = idNumber == null ? "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(shortName, shortName)
                : "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\",\"idNumber\":\"%s\"}".formatted(shortName, shortName, idNumber);
        var r = api.post(admin, "/api/tenant/courses", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String createGroup(String course, String name) {
        var r = api.post(admin, "/api/tenant/courses/" + course + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String createCohort(String name, String idNumber) {
        String body = idNumber == null ? "{\"name\":\"%s\"}".formatted(name) : "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, idNumber);
        var r = api.post(admin, "/api/tenant/cohorts", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String email(String username) { return username + "@" + t.slug() + ".test"; }

    private <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    /** No hay editor de roles: el permiso se concede por SQL (con la RLS de la institución) al rol de todo usuario. */
    private void grantToUserRole(String capability) {
        sql(jdbc -> jdbc.update("""
                INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission)
                SELECT gen_random_uuid(), r.tenant_id, r.id, ?, n.id, 1 FROM role r JOIN scope_node n ON n.tenant_id = r.tenant_id AND n.level = 10
                WHERE r.code = 'user'""", capability));
        permissions.invalidateCaches();
    }

    private void closePeriodOf(String course) {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + course, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    private MvcTestResult preview(String token, String csv) {
        return api.postCsv(token, PREVIEW, csv);
    }

    /** Las filas de una vista previa que respondió 200. */
    private static List<Map<String, Object>> rows(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.rows");
    }

    private static Map<String, Object> summary(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.summary");
    }

    private static Map<String, Object> line(List<Map<String, Object>> rows, int line) {
        return rows.stream().filter(r -> ((Number) r.get("line")).intValue() == line).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<String> problems(Map<String, Object> row) { return (List<String>) row.get("problems"); }

    @SuppressWarnings("unchecked")
    private static List<String> notes(Map<String, Object> row) { return (List<String>) row.get("notes"); }

    // ================================================================== pruebas

    @Test
    void aRowPerOutcome() {
        api.createUser(admin, "beto");
        String csv = """
                correo,nombre,rol
                ana@nueva.test,Ana Nueva,
                %s,Otro Nombre,admin
                malo,Sin Correo,
                ,Sin Nada,
                carla@nueva.test,,
                """.formatted(email("BETO"));

        MvcTestResult r = preview(admin, csv);
        List<Map<String, Object>> rows = rows(r);

        assertThat(rows).extracting(m -> m.get("line")).containsExactly(2, 3, 4, 5, 6);
        assertThat(line(rows, 2)).containsEntry("outcome", "CREATE").containsEntry("email", "ana@nueva.test").containsEntry("username", "ana");
        assertThat(problems(line(rows, 2))).isEmpty();
        // cuenta existente (el correo no distingue mayúsculas): su usuario de siempre, y el rol se ignora con una nota
        assertThat(line(rows, 3)).containsEntry("outcome", "EXISTING").containsEntry("username", "beto");
        assertThat(problems(line(rows, 3))).isEmpty();
        assertThat(notes(line(rows, 3))).containsExactly("role-ignored-existing");
        assertThat(line(rows, 4)).containsEntry("outcome", "ERROR");
        assertThat(problems(line(rows, 4))).containsExactly("email-invalid");
        assertThat(problems(line(rows, 5))).containsExactly("email-missing");
        assertThat(line(rows, 6)).containsEntry("outcome", "ERROR");
        assertThat(problems(line(rows, 6))).containsExactly("name-missing");

        assertThat(summary(r)).containsEntry("newAccounts", 1).containsEntry("existingAccounts", 1).containsEntry("assignments", 0)
                .containsEntry("errorRows", 3).containsEntry("freeSeats", null).containsEntry("fits", true);
    }

    @Test
    void rowsOfTheSamePersonAreGroupedByEmail() {
        createCourse("LEN101", null);
        String csv = """
                correo;nombre;usuario;idioma;curso
                ana@nueva.test;Ana Nueva;;;MAT101
                beto@nueva.test;Beto;;;MAT101
                ANA@Nueva.test;Ana Distinta;;;LEN101
                ana@nueva.test;Ana Nueva;;;LEN101
                """;

        MvcTestResult r = preview(admin, csv);
        List<Map<String, Object>> rows = rows(r);

        assertThat(rows).extracting(m -> m.get("outcome")).containsOnly("CREATE");
        assertThat(rows).extracting(m -> m.get("username")).containsExactly("ana", "beto", "ana", "ana");
        assertThat(notes(line(rows, 2))).isEmpty();
        // la segunda fila de Ana trae otro nombre: los datos de la cuenta salen de la primera y el informe lo anota
        assertThat(notes(line(rows, 4))).containsExactly("account-data-ignored");
        assertThat(notes(line(rows, 5))).isEmpty();
        assertThat(summary(r)).containsEntry("newAccounts", 2).containsEntry("existingAccounts", 0).containsEntry("assignments", 4)
                .containsEntry("errorRows", 0);

        // un error de la cuenta (sin nombre en su primera fila) es de todas sus filas: sin cuenta no hay asignaciones
        List<Map<String, Object>> broken = rows(preview(admin, """
                correo,nombre,curso
                dani@nueva.test,,MAT101
                dani@nueva.test,Dani,LEN101
                """));
        assertThat(broken).allSatisfy(row -> {
            assertThat(row).containsEntry("outcome", "ERROR");
            assertThat(problems(row)).containsExactly("name-missing");
        });
    }

    @Test
    void derivedUsernamesNeverCollide() {
        api.createUser(admin, "ana");
        String csv = """
                correo,nombre,usuario
                ana@a.org,Ana A,
                ana@b.org,Ana B,
                Jósé.Ñu+x@c.org,José,
                ab@d.org,Ab,
                e@e.org,E,ana
                f@f.org,F,ana2
                g@g.org,G,Gabi.Perez
                h@h.org,H,h b
                gabi.perez@i.org,Gabi I,
                %1$s@j.org,Larga J,
                %1$s@k.org,Larga K,
                """.formatted("x".repeat(70));

        List<Map<String, Object>> rows = rows(preview(admin, csv));

        // «ana» ya existe en la institución; la segunda «ana» del archivo no puede quedarse con la primera
        assertThat(line(rows, 2)).containsEntry("outcome", "CREATE").containsEntry("username", "ana2");
        assertThat(line(rows, 3)).containsEntry("outcome", "CREATE").containsEntry("username", "ana3");
        // sin tildes, en minúsculas, lo que no vale pasa a «.» y los puntos repetidos colapsan
        assertThat(line(rows, 4)).containsEntry("username", "jose.nu.x");
        // menos de 3 caracteres: se completa con dígitos
        assertThat(line(rows, 5)).containsEntry("username", "ab1");
        // el indicado ya existe (en la institución o en una fila anterior del archivo)
        assertThat(problems(line(rows, 6))).containsExactly("username-taken");
        assertThat(problems(line(rows, 7))).containsExactly("username-taken");
        // el indicado se pasa a minúsculas y se anota
        assertThat(line(rows, 8)).containsEntry("outcome", "CREATE").containsEntry("username", "gabi.perez");
        assertThat(notes(line(rows, 8))).containsExactly("username-lowercased");
        assertThat(problems(line(rows, 9))).containsExactly("username-invalid");
        // el derivado no repite el indicado en una fila anterior
        assertThat(line(rows, 10)).containsEntry("outcome", "CREATE").containsEntry("username", "gabi.perez2");
        // como mucho 64 caracteres, también con el sufijo
        assertThat(line(rows, 11)).containsEntry("outcome", "CREATE").containsEntry("username", "x".repeat(64));
        assertThat(line(rows, 12)).containsEntry("outcome", "CREATE").containsEntry("username", "x".repeat(63) + "2");
    }

    @Test
    void referencesThatDoNotExistAreRowErrors() {
        createGroup(mat, "A");
        String csv = """
                correo,nombre,rol,cohorte,curso,rol_curso,paralelo,idioma
                p1@x.org,P1,,NOEXISTE,,,,
                p2@x.org,P2,,,NOEXISTE,,,
                p3@x.org,P3,,,,,A,
                p4@x.org,P4,,,MAT101,decano,,
                p5@x.org,P5,,,MAT101,,Z,
                p6@x.org,P6,nada,,,,,
                p7@x.org,P7,,,,,,fr
                p8@x.org,P8,TEACHER,,M-2026,Teacher,a,EN
                p9@x.org,P9,,,,student,,
                """;

        List<Map<String, Object>> rows = rows(preview(admin, csv));

        assertThat(problems(line(rows, 2))).containsExactly("cohort-not-found");
        assertThat(problems(line(rows, 3))).containsExactly("course-not-found");
        assertThat(problems(line(rows, 4))).containsExactly("group-without-course");
        assertThat(problems(line(rows, 5))).containsExactly("course-role-not-found");
        assertThat(problems(line(rows, 6))).containsExactly("group-not-found");
        assertThat(problems(line(rows, 7))).containsExactly("role-not-found");
        assertThat(problems(line(rows, 8))).containsExactly("locale-invalid");
        // códigos sin distinguir mayúsculas; curso por id_number y paralelo por nombre
        assertThat(line(rows, 9)).containsEntry("outcome", "CREATE");
        assertThat(problems(line(rows, 9))).isEmpty();
        assertThat(rows.subList(0, 7)).allSatisfy(row -> assertThat(row).containsEntry("outcome", "ERROR"));
        // un rol de curso sin curso no tiene efecto: la fila pasa, con una nota
        assertThat(line(rows, 10)).containsEntry("outcome", "CREATE");
        assertThat(notes(line(rows, 10))).containsExactly("course-role-without-course");
        assertThat(notes(line(rows, 9))).isEmpty();
    }

    @Test
    void aTeacherRestrictedToASectionCannotEnrolInThatCourse() {
        String len = createCourse("LEN101", null);
        String section = createGroup(mat, "A");
        String profe = api.createUser(admin, "profe");
        for (String course : List.of(mat, len)) {
            assertThat(api.post(admin, "/api/tenant/courses/" + course + "/enrollments",
                    "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(profe))).hasStatus(201);
        }
        assertThat(api.post(admin, "/api/tenant/courses/" + mat + "/groups/" + section + "/members",
                "{\"userIds\":[\"%s\"]}".formatted(profe))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/courses/" + mat + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        grantToUserRole("users:manage");
        String token = api.login("profe", "ClaveUser123");
        String csv = """
                correo,nombre,curso
                p1@x.org,P1,MAT101
                p2@x.org,P2,LEN101
                """;

        // docente del curso (enrol:manage), pero con la vista limitada a su paralelo: como al matricular a mano, no puede
        List<Map<String, Object>> rows = rows(preview(token, csv));
        assertThat(problems(line(rows, 2))).containsExactly("course-forbidden");
        assertThat(line(rows, 3)).containsEntry("outcome", "CREATE");

        // sin paralelos separados deja de estar limitado
        assertThat(api.put(admin, "/api/tenant/courses/" + mat + "/groups/mode", "{\"mode\":\"NONE\"}")).hasStatusOk();
        assertThat(rows(preview(token, csv))).extracting(m -> m.get("outcome")).containsOnly("CREATE");
    }

    @Test
    void anAmbiguousCohortNameIsAnError() {
        createCohort("8.º B", null);
        createCohort("8.º B", null);
        createCohort("8.º B", "8B-1");

        List<Map<String, Object>> rows = rows(preview(admin, """
                correo,nombre,cohorte
                p1@x.org,P1,8.º B
                p2@x.org,P2,8B-1
                """));

        assertThat(line(rows, 2)).containsEntry("outcome", "ERROR");
        assertThat(problems(line(rows, 2))).containsExactly("cohort-ambiguous");
        assertThat(line(rows, 3)).containsEntry("outcome", "CREATE");
    }

    @Test
    void permissionsAreCheckedPerRow() {
        createCohort("8.º A", "8A");
        createGroup(mat, "A");
        api.createUser(admin, "secre");
        grantToUserRole("users:manage");
        String secre = api.login("secre", "ClaveUser123");
        String csv = """
                correo,nombre,rol,cohorte,curso,paralelo
                r1@x.org,R1,teacher,,,
                r2@x.org,R2,,8A,,
                r3@x.org,R3,,,MAT101,
                r4@x.org,R4,,,,
                r5@x.org,R5,,,MAT101,A
                """;

        // solo users:manage: el rol, la cohorte y el curso se rechazan por fila; la fila sin asignaciones pasa
        List<Map<String, Object>> rows = rows(preview(secre, csv));
        assertThat(problems(line(rows, 2))).containsExactly("role-forbidden");
        assertThat(problems(line(rows, 3))).containsExactly("cohort-forbidden");
        assertThat(problems(line(rows, 4))).containsExactly("course-forbidden");
        assertThat(line(rows, 5)).containsEntry("outcome", "CREATE");
        assertThat(problems(line(rows, 6))).containsExactly("course-forbidden");

        // con enrol:manage, el curso pasa; con paralelo falta group:manage
        grantToUserRole("enrol:manage");
        rows = rows(preview(secre, csv));
        assertThat(line(rows, 4)).containsEntry("outcome", "CREATE");
        assertThat(problems(line(rows, 6))).containsExactly("group-forbidden");
        assertThat(problems(line(rows, 2))).containsExactly("role-forbidden");

        // el administrador lo puede todo
        assertThat(rows(preview(admin, csv))).extracting(m -> m.get("outcome")).containsOnly("CREATE");
    }

    @Test
    void aClosedPeriodCourseIsARowError() {
        createCourse("LEN101", null);
        closePeriodOf(mat);

        List<Map<String, Object>> rows = rows(preview(admin, """
                correo,nombre,curso
                p1@x.org,P1,MAT101
                p2@x.org,P2,LEN101
                """));

        assertThat(line(rows, 2)).containsEntry("outcome", "ERROR");
        assertThat(problems(line(rows, 2))).containsExactly("course-read-only");
        assertThat(line(rows, 3)).containsEntry("outcome", "CREATE");
    }

    @Test
    void theSummarySaysWhetherTheNewAccountsFit() {
        api.createUser(admin, "beto");
        String csv = """
                correo,nombre,cohorte
                n1@x.org,N1,
                n2@x.org,N2,
                n3@x.org,N3,
                %s,Beto,
                malo,Malo,
                n4@x.org,N4,NOEXISTE
                """.formatted(email("beto"));

        when(slots.freeSeats()).thenReturn(OptionalInt.of(2));
        assertThat(summary(preview(admin, csv))).containsEntry("newAccounts", 3).containsEntry("existingAccounts", 1)
                .containsEntry("errorRows", 2).containsEntry("freeSeats", 2).containsEntry("fits", false);

        when(slots.freeSeats()).thenReturn(OptionalInt.of(3));
        assertThat(summary(preview(admin, csv))).containsEntry("freeSeats", 3).containsEntry("fits", true);

        when(slots.freeSeats()).thenReturn(OptionalInt.empty());
        assertThat(summary(preview(admin, csv))).containsEntry("freeSeats", null).containsEntry("fits", true);
    }

    @Test
    void thePreviewWritesNothing() {
        createCohort("8.º A", "8A");
        createGroup(mat, "A");
        api.createUser(admin, "beto");
        String counts = """
                SELECT (SELECT count(*) FROM app_user) || ' ' || (SELECT count(*) FROM cohort_member) || ' ' || (SELECT count(*) FROM enrollment)
                    || ' ' || (SELECT count(*) FROM role_assignment) || ' ' || (SELECT count(*) FROM course_group_member)
                    || ' ' || (SELECT count(*) FROM user_import_job) || ' ' || (SELECT count(*) FROM user_import_row)
                    || ' ' || (SELECT count(*) FROM welcome_queue)""";
        String before = sql(jdbc -> jdbc.queryForObject(counts, String.class));
        mails.clear();

        List<Map<String, Object>> rows = rows(preview(admin, """
                correo,nombre,rol,cohorte,curso,paralelo
                nueva@x.org,Nueva,teacher,8A,MAT101,A
                %s,Beto,,8A,MAT101,A
                """.formatted(email("beto"))));

        assertThat(rows).extracting(m -> m.get("outcome")).containsExactly("CREATE", "EXISTING");
        String after = sql(jdbc -> jdbc.queryForObject(counts, String.class));
        assertThat(after).isEqualTo(before);
        assertThat(mails.sent()).isEmpty();
        assertThat(mails.bulk()).isEmpty();
    }

    @Test
    void aHostileEmailCellIsAnsweredQuickly() {
        // «x@» y muchos «.a» que fallan al final: la expresión del correo retrocedía de forma cuadrática (~media hora con 2 MB)
        String hostile = "x@" + ".a".repeat(1_000_000) + "@";
        String csv = "correo,nombre\n" + hostile + ",Ana\nbeto@x.org,Beto\n";

        MvcTestResult r = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> preview(admin, csv));

        List<Map<String, Object>> rows = rows(r);
        assertThat(problems(line(rows, 2))).containsExactly("cell-too-long");
        assertThat(line(rows, 3)).containsEntry("outcome", "CREATE");
    }

    @Test
    void anEmailLongerThan254CharactersIsInvalid() {
        String longest = "a".repeat(248) + "@x.org";                  // 254: el máximo de una dirección
        String tooLong = "b".repeat(249) + "@x.org";                  // 255
        String hostile = "x@" + ".a".repeat(498) + "@";               // 999: cabe en la celda, pero no se evalúa la expresión
        String csv = "correo,nombre\n%s,Larga\n%s,Demasiado\n%s,Hostil\n".formatted(longest, tooLong, hostile);

        List<Map<String, Object>> rows = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> rows(preview(admin, csv)));

        assertThat(line(rows, 2)).containsEntry("outcome", "CREATE");
        assertThat(problems(line(rows, 3))).containsExactly("email-invalid");
        assertThat(problems(line(rows, 4))).containsExactly("email-invalid");
    }

    @Test
    void withoutUsersManageIs403() {
        api.createUser(admin, "alumno");
        String alumno = api.login("alumno", "ClaveUser123");

        assertThat(preview(alumno, "correo,nombre\nana@x.org,Ana\n")).hasStatus(403);
    }

    @Test
    void aFileErrorIs422WithItsReason() {
        MvcTestResult r = preview(admin, "nombre,curso\nAna,MAT101\n");

        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("IMPORT_FILE_INVALID");
        assertThat(TenantApi.<String>json(r, "$.reason")).isEqualTo("no-email-column");
        assertThat(TenantApi.<String>json(r, "$.detail")).contains("correo");
    }

    @Test
    void everyProblemNoteAndFileReasonHasItsTextInBothLanguages() {
        assertThat(RowValidator.PROBLEMS).contains("cell-too-long");
        for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.ENGLISH)) {
            for (String p : RowValidator.PROBLEMS) assertThat(messages.getMessage("import.problem." + p, null, null, locale)).as(p).isNotBlank();
            for (String n : RowValidator.NOTES) assertThat(messages.getMessage("import.note." + n, null, null, locale)).as(n).isNotBlank();
            for (String f : List.of("too-large", "too-many-rows", "not-utf8", "no-header", "no-email-column")) {
                assertThat(messages.getMessage("import.file." + f, null, null, locale)).as(f).isNotBlank();
            }
        }
        assertThat(messages.getMessage("import.problem.course-read-only", null, Locale.ENGLISH))
                .isNotEqualTo(messages.getMessage("import.problem.course-read-only", null, Locale.forLanguageTag("es")));
    }

    /** En inglés el paralelo es «section» y el periodo «term», como en el resto de textos (p. ej. {@code error.group.*}). */
    @Test
    void theEnglishTextsSaySectionAndTerm() throws java.io.IOException {
        java.util.Properties en = new java.util.Properties();
        try (var in = getClass().getResourceAsStream("/messages_en.properties")) {
            en.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }
        List<String> importKeys = en.stringPropertyNames().stream().filter(k -> k.startsWith("import.")).sorted().toList();
        assertThat(importKeys).isNotEmpty();
        for (String key : importKeys) {
            assertThat(en.getProperty(key)).as(key).doesNotContainIgnoringCase("group").doesNotContainIgnoringCase("period");
        }
        assertThat(en.getProperty("import.problem.group-not-found")).contains("section");
        assertThat(en.getProperty("import.problem.course-read-only")).contains("term");
    }
}
