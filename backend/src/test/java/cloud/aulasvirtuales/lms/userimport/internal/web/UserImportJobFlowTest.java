package cloud.aulasvirtuales.lms.userimport.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.userimport.internal.UserImportJobs;
import cloud.aulasvirtuales.lms.userimport.internal.WelcomeJobs;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * La carga masiva en segundo plano: lanzar ({@code POST /api/tenant/user-imports}), procesar por tandas actuando como quien la lanzó,
 * el informe por fila y la limpieza. Con la imposición del plan activa (como las pruebas de cobros, mismo contexto de Spring) y un
 * plan de prueba creado por SQL de superusuario, así los cupos son los reales: {@code freeSeats()} al lanzar y {@code requireSlot()}
 * al crear cada cuenta.
 */
@TestPropertySource(properties = "app.billing.enforce-plan=true")
class UserImportJobFlowTest extends AbstractIntegrationTest {

    private static final String IMPORTS = "/api/tenant/user-imports";
    private static final String PLAN_ID = "00000000-0000-0000-0000-00000000b0c1";
    private static final String PLAN_CODE = "IMPORTJOBS";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @Autowired ApplicationEventPublisher events;
    @Autowired Permissions permissions;
    @Autowired UserAccounts accounts;
    @Autowired UserImportJobs jobs;
    @Autowired WelcomeJobs welcomes;
    @Autowired RecordingEmailSender mails;
    @Autowired MessageSource messages;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String mat;

    @BeforeEach
    void seed() {
        t = fixtures.provision("carga");
        superuser("INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, active, sort_order) VALUES ('%s', '%s', 'Carga', 'TIERED', 500, 500, false, 93) ON CONFLICT (code) DO NOTHING"
                        .formatted(PLAN_ID, PLAN_CODE),
                "UPDATE billing_plan SET max_users = 500 WHERE code = '%s'".formatted(PLAN_CODE),
                """
                INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, effective_from, current_period_start,
                    current_period_end, cancel_at_period_end, note)
                VALUES (gen_random_uuid(), '%s', '%s', 'MONTHLY', 'MANUAL', 'ACTIVE', now() - interval '1 day', now() - interval '1 day',
                    now() + interval '30 days', false, 'prueba carga masiva')""".formatted(t.tenantId(), PLAN_ID));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        mat = createCourse("MAT101", "M-2026");
        mails.clear();
    }

    @AfterEach
    void dropPlan() {
        superuser("DELETE FROM tenant_subscription WHERE plan_id = '%s'".formatted(PLAN_ID), "DELETE FROM billing_plan WHERE code = '%s'".formatted(PLAN_CODE));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
    }

    // ================================================================== ayudas

    private void superuser(String... statements) {
        try (Connection c = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); Statement st = c.createStatement()) {
            for (String s : statements) st.execute(s);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tope de usuarios del plan de la institución (usuarios activos del mes, ADR-0101). */
    private void capUsers(int maxUsers) {
        superuser("UPDATE billing_plan SET max_users = %d WHERE code = '%s'".formatted(maxUsers, PLAN_CODE));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
    }

    private <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    private String nationalIdWhere(String condition) {
        return this.<String>sql(jdbc -> jdbc.queryForObject("SELECT national_id FROM app_user WHERE " + condition, String.class));
    }

    private long count(String query, Object... args) {
        return sql(jdbc -> jdbc.queryForObject(query, Long.class, args));
    }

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
        var r = api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, idNumber));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String email(String username) { return username + "@" + t.slug() + ".test"; }

    /** El permiso se concede o se quita por SQL (con la RLS de la institución) al rol de todo usuario. */
    private void grantToUserRole(String capability) {
        sql(jdbc -> jdbc.update("""
                INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission)
                SELECT gen_random_uuid(), r.tenant_id, r.id, ?, n.id, 1 FROM role r JOIN scope_node n ON n.tenant_id = r.tenant_id AND n.level = 10
                WHERE r.code = 'user'""", capability));
        permissions.invalidateCaches();
    }

    private void revokeFromUserRole(String capability) {
        sql(jdbc -> jdbc.update("DELETE FROM role_capability WHERE capability_code = ? AND role_id = (SELECT id FROM role WHERE code = 'user')", capability));
        permissions.invalidateCaches();
    }

    private MvcTestResult launch(String token, String csv, boolean sendWelcome) {
        return api.postCsv(token, IMPORTS + "?sendWelcome=" + sendWelcome, csv);
    }

    /** Lanza (202) y devuelve el id del trabajo. */
    private String launched(String token, String csv, boolean sendWelcome) {
        MvcTestResult r = launch(token, csv, sendWelcome);
        assertThat(r).hasStatus(202);
        return TenantApi.json(r, "$.id");
    }

    private int process() { return TenantContext.runAs(t.tenantId(), () -> jobs.process()); }

    private Map<String, Object> job(String id) {
        MvcTestResult r = api.get(admin, IMPORTS + "/" + id);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$");
    }

    /** Las líneas del informe (sin la BOM), comprobando la BOM. */
    private List<String> report(String token, String id) {
        MvcTestResult r = api.get(token, IMPORTS + "/" + id + "/report");
        assertThat(r).hasStatusOk();
        byte[] bytes = r.getResponse().getContentAsByteArray();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly(0xEF, 0xBB, 0xBF);
        return List.of(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).split("\r\n"));
    }

    private static String reportLine(List<String> lines, int line) {
        return lines.stream().filter(l -> l.startsWith(line + ";")).findFirst().orElseThrow();
    }

    private String text(String key, String lang) { return messages.getMessage(key, null, Locale.forLanguageTag(lang)); }

    private UUID userIdOf(String emailOrUsername) {
        return TenantContext.runAs(t.tenantId(), () -> accounts.findByLogin(emailOrUsername).orElseThrow().id());
    }

    private boolean exists(String emailOrUsername) {
        return TenantContext.runAs(t.tenantId(), () -> accounts.findByLogin(emailOrUsername).isPresent());
    }

    private static String people(int from, int to, String extra) {
        return IntStream.rangeClosed(from, to).mapToObj(i -> "p%02d@lote.test;Persona %d".formatted(i, i) + (extra.isEmpty() ? "" : ";" + extra))
                .collect(Collectors.joining("\n", "", "\n"));
    }

    // ================================================================== pruebas

    @Test
    void aFileCreatesAccountsAssignsAndReportsPerRow() {
        String groupA = createGroup(mat, "A");
        String len = createCourse("LEN101", null);
        String cohort = createCohort("8.º A", "8A");
        String beto = api.createUser(admin, "beto");
        String csv = """
                correo;nombre;usuario;rol;cohorte;curso;rol_curso;paralelo
                ana@nueva.test;Ana Nueva;;teacher;8A;MAT101;;A
                ana@nueva.test;Ana Nueva;;;;LEN101;teacher;
                %s;Beto;;;8A;M-2026;;
                carla@nueva.test;Carla;;;NOEXISTE;;;
                malo;Malo;;;;;;
                """.formatted(email("beto"));

        MvcTestResult r = launch(admin, csv, true);
        assertThat(r).hasStatus(202);
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<Map<String, Object>>json(r, "$")).containsEntry("status", "PENDING").containsEntry("sendWelcome", true)
                .containsEntry("totalRows", 5).containsEntry("totalPeople", 2).containsEntry("processedPeople", 0).containsEntry("errorRows", 2)
                .containsEntry("createdBy", t.adminUserId().toString());
        // el archivo no se procesa en la petición: nada creado todavía
        assertThat(exists("ana@nueva.test")).isFalse();

        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("processedPeople", 2).containsEntry("createdCount", 1)
                .containsEntry("existingCount", 1).containsEntry("errorRows", 2);
        UUID ana = userIdOf("ana@nueva.test");
        // cuenta nueva, activa y sin contraseña; rol añadido (no reemplaza)
        assertThat(count("SELECT count(*) FROM app_user WHERE id = ? AND password_hash IS NULL AND status = 'ACTIVE' AND username = 'ana'", ana)).isEqualTo(1);
        assertThat(TenantContext.runAs(t.tenantId(), () -> permissions.rolesOf(ana))).contains("teacher");
        assertThat(count("SELECT count(*) FROM cohort_member WHERE cohort_id = ?::uuid AND user_id IN (?, ?::uuid)", cohort, ana, beto)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid AND user_id IN (?, ?::uuid)", mat, ana, beto)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid AND user_id = ? AND role_code = 'teacher'", len, ana)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM course_group_member WHERE group_id = ?::uuid AND user_id = ?", groupA, ana)).isEqualTo(1);
        assertThat(exists("carla@nueva.test")).isFalse();

        List<String> lines = report(admin, id);
        assertThat(lines).hasSize(6);
        assertThat(api.get(admin, IMPORTS + "/" + id + "/report").getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"importacion-%s.csv\"".formatted(LocalDate.now(ZoneOffset.UTC)));
        assertThat(lines.get(0)).isEqualTo("linea;correo;usuario;resultado;motivo");
        assertThat(reportLine(lines, 2)).isEqualTo("2;ana@nueva.test;ana;CREADA;");
        assertThat(reportLine(lines, 3)).isEqualTo("3;ana@nueva.test;ana;CREADA;");
        assertThat(reportLine(lines, 4)).isEqualTo("4;%s;beto;EXISTENTE;".formatted(email("beto")));
        assertThat(reportLine(lines, 5)).isEqualTo("5;carla@nueva.test;;ERROR;" + text("import.problem.cohort-not-found", "es"));
        assertThat(reportLine(lines, 6)).isEqualTo("6;malo;;ERROR;" + text("import.problem.email-invalid", "es"));
    }

    @Test
    void theJobDoesNotStartIfTheNewAccountsDoNotFit() {
        capUsers(3);   // el admin ocupa 1: quedan 2 libres
        String csv = """
                correo,nombre
                n1@x.org,N1
                n2@x.org,N2
                n3@x.org,N3
                malo,Malo
                """;

        MvcTestResult r = launch(admin, csv, true);

        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("IMPORT_EXCEEDS_PLAN");
        assertThat(TenantApi.<Integer>json(r, "$.newAccounts")).isEqualTo(3);
        assertThat(TenantApi.<Integer>json(r, "$.freeSeats")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM user_import_job")).isZero();

        // con un cupo más, cabe
        capUsers(4);
        assertThat(launch(admin, csv, true)).hasStatus(202);
    }

    @Test
    void onlyOneActiveJobPerTenant() {
        launched(admin, "correo,nombre\nn1@x.org,N1\n", true);

        MvcTestResult busy = launch(admin, "correo,nombre\nn2@x.org,N2\n", true);
        assertThat(busy).hasStatus(409);
        assertThat(TenantApi.<String>json(busy, "$.code")).isEqualTo("IMPORT_BUSY");

        process();
        assertThat(launch(admin, "correo,nombre\nn2@x.org,N2\n", true)).hasStatus(202);

        // ninguna fila válida: 422
        process();
        MvcTestResult invalid = launch(admin, "correo,nombre\nmalo,Malo\n,Sin correo\n", true);
        assertThat(invalid).hasStatus(422);
        assertThat(TenantApi.<String>json(invalid, "$.code")).isEqualTo("IMPORT_FILE_INVALID");
        assertThat(TenantApi.<String>json(invalid, "$.reason")).isEqualTo("no-valid-rows");
    }

    @Test
    void existingAccountsKeepNameUsernameAndRoles() {
        String beto = api.createUser(admin, "beto");
        String csv = """
                correo,nombre,usuario,rol,curso
                %s,Otro Nombre,otro,admin,MAT101
                """.formatted(email("BETO"));

        String id = launched(admin, csv, true);
        process();

        Map<String, Object> user = TenantApi.json(api.get(admin, "/api/tenant/users/" + beto), "$.user");
        assertThat(user).containsEntry("username", "beto").containsEntry("displayName", "Usuario beto");
        assertThat(TenantContext.runAs(t.tenantId(), () -> permissions.rolesOf(UUID.fromString(beto)))).doesNotContain("admin");
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid AND user_id = ?::uuid", mat, beto)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM welcome_queue")).isZero();
        assertThat(reportLine(report(admin, id), 2))
                .isEqualTo("2;%s;beto;EXISTENTE;%s".formatted(email("BETO"), text("import.note.role-ignored-existing", "es")));
    }

    @Test
    void aNewAccountGetsItsNationalId() {
        String id = launched(admin, "correo,nombre,cedula\nana@nueva.test,Ana,0912345678\nbeto@nueva.test,Beto,\n", false);
        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 2);
        assertThat(nationalIdWhere("email = 'ana@nueva.test'"))
                .isEqualTo("0912345678");
        assertThat(nationalIdWhere("email = 'beto@nueva.test'")).isNull();
    }

    @Test
    void aTooLongNationalIdIsARowProblem() {
        // una fila válida deja lanzar el trabajo (con ninguna válida se rechaza el archivo); la otra queda en el informe
        String id = launched(admin, "correo,nombre,cedula\nana@nueva.test,Ana,%s\nbeto@nueva.test,Beto,1\n".formatted("1".repeat(31)), false);
        process();

        assertThat(job(id)).containsEntry("errorRows", 1).containsEntry("createdCount", 1);
        assertThat(reportLine(report(admin, id), 2)).contains(text("import.problem.national-id-invalid", "es"));
        assertThat(exists("ana@nueva.test")).isFalse();
        assertThat(exists("beto@nueva.test")).isTrue();
    }

    @Test
    void anExistingAccountKeepsItsNationalId() {
        String beto = api.createUser(admin, "beto");
        assertThat(api.patch(admin, "/api/tenant/users/" + beto, "{\"nationalId\":\"1111111111\"}")).hasStatusOk();
        String sin = api.createUser(admin, "sinced");

        launched(admin, "correo,nombre,cedula\n%s,Beto,2222222222\n%s,Sin,3333333333\n".formatted(email("BETO"), email("sinced")), false);
        process();

        assertThat(nationalIdWhere("id = '" + beto + "'")).isEqualTo("1111111111");
        assertThat(nationalIdWhere("id = '" + sin + "'")).isNull();
    }

    @Test
    void eachPassProcessesAtMostTwentyFivePeople() {
        String csv = "correo;nombre;curso\n" + people(1, 30, "MAT101") + "p01@lote.test;Persona 1;\np02@lote.test;Persona 2;\n";
        String id = launched(admin, csv, false);
        assertThat(job(id)).containsEntry("totalRows", 32).containsEntry("totalPeople", 30);

        process();

        assertThat(job(id)).containsEntry("status", "RUNNING").containsEntry("processedPeople", 25).containsEntry("createdCount", 25);
        assertThat(count("SELECT count(*) FROM app_user WHERE email LIKE '%@lote.test'")).isEqualTo(25);
        assertThat(count("SELECT count(DISTINCT email_key) FROM user_import_row WHERE status = 'PENDING'")).isEqualTo(5);
        // las dos filas de las primeras personas se trataron en la misma pasada que su cuenta
        assertThat(count("SELECT count(*) FROM user_import_row WHERE email_key IN ('p01@lote.test', 'p02@lote.test') AND status = 'DONE'")).isEqualTo(4);

        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("processedPeople", 30).containsEntry("createdCount", 30)
                .containsEntry("errorRows", 0);
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid", mat)).isEqualTo(30);
    }

    @Test
    void aRestartMidJobResumesWithoutDuplicates() {
        String csv = """
                correo,nombre,curso
                ana@nueva.test,Ana,MAT101
                beto@nueva.test,Beto,MAT101
                carla@nueva.test,Carla,MAT101
                """;
        String id = launched(admin, csv, true);
        UUID jobId = UUID.fromString(id);

        // Ana: la pasada anterior se cortó tras crear su cuenta (con su bienvenida) y antes de matricularla
        UUID ana = TenantContext.runAs(t.tenantId(), () -> accounts.createWithoutPassword(
                new NewUserWithoutPassword("ana", "ana@nueva.test", "Ana", "es")).id());
        sql(jdbc -> {
            jdbc.update("INSERT INTO welcome_queue (id, tenant_id, user_id, job_id, status, attempts) VALUES (gen_random_uuid(), ?, ?, ?, 'PENDING', 0)",
                    t.tenantId(), ana, jobId);
            jdbc.update("UPDATE user_import_row SET user_id = ?, username = 'ana', outcome = 'CREATED' WHERE email_key = 'ana@nueva.test'", ana);
            return jdbc.update("UPDATE user_import_job SET status = 'RUNNING', started_at = now(), created_count = 1 WHERE id = ?", jobId);
        });
        // Beto: su cuenta ya existe por correo (creada fuera de la carga) y sus filas siguen PENDING sin cuenta anotada
        UUID beto = TenantContext.runAs(t.tenantId(), () -> accounts.createWithoutPassword(
                new NewUserWithoutPassword("beto", "beto@nueva.test", "Beto", "es")).id());

        process();
        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("processedPeople", 3).containsEntry("createdCount", 2)
                .containsEntry("existingCount", 1).containsEntry("errorRows", 0).containsEntry("welcomesQueued", 2);
        assertThat(count("SELECT count(*) FROM app_user WHERE email LIKE '%@nueva.test'")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid", mat)).isEqualTo(3);
        // ni segunda bienvenida para Ana ni ninguna para Beto, que ya existía
        assertThat(count("SELECT count(*) FROM welcome_queue WHERE user_id = ?", ana)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM welcome_queue WHERE user_id = ?", beto)).isZero();
        List<String> lines = report(admin, id);
        assertThat(reportLine(lines, 2)).isEqualTo("2;ana@nueva.test;ana;CREADA;");
        assertThat(reportLine(lines, 3)).isEqualTo("3;beto@nueva.test;beto;EXISTENTE;");
        assertThat(reportLine(lines, 4)).isEqualTo("4;carla@nueva.test;carla;CREADA;");
    }

    @Test
    void somethingThatChangedSinceThePreviewIsDetected() {
        String cohort = createCohort("8.º A", "8A");
        String id = launched(admin, """
                correo,nombre,cohorte
                ana@nueva.test,Ana,8A
                beto@nueva.test,Beto,
                """, true);

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohort)).hasStatus(204);
        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 1).containsEntry("errorRows", 1);
        // sin ninguna fila válida, Ana no se crea; Beto sí
        assertThat(exists("ana@nueva.test")).isFalse();
        assertThat(exists("beto@nueva.test")).isTrue();
        assertThat(reportLine(report(admin, id), 2)).isEqualTo("2;ana@nueva.test;;ERROR;" + text("import.problem.cohort-not-found", "es"));
    }

    @Test
    void seatsTakenMidJobFailOnlyTheNewAccounts() {
        String cohort = createCohort("8.º A", "8A");
        api.createUser(admin, "beto");
        capUsers(5);   // admin + beto: quedan 3 libres, justo las 3 cuentas nuevas
        String id = launched(admin, """
                correo,nombre,cohorte
                n1@x.org,N1,
                n2@x.org,N2,8A
                n3@x.org,N3,
                %s,Beto,8A
                """.formatted(email("beto")), true);

        // mientras tanto otro administrador da de alta a dos personas
        api.createUser(admin, "otra1");
        api.createUser(admin, "otra2");
        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 1).containsEntry("existingCount", 1)
                .containsEntry("errorRows", 2);
        assertThat(exists("n1@x.org")).isTrue();
        assertThat(exists("n2@x.org")).isFalse();
        assertThat(exists("n3@x.org")).isFalse();
        // la persona que ya tenía cuenta sigue con sus asignaciones
        assertThat(count("SELECT count(*) FROM cohort_member WHERE cohort_id = ?::uuid", cohort)).isEqualTo(1);
        List<String> lines = report(admin, id);
        assertThat(reportLine(lines, 3)).isEqualTo("3;n2@x.org;;ERROR;" + text("import.problem.no-seats", "es"));
        assertThat(reportLine(lines, 4)).isEqualTo("4;n3@x.org;;ERROR;" + text("import.problem.no-seats", "es"));
        assertThat(reportLine(lines, 5)).isEqualTo("5;%s;beto;EXISTENTE;".formatted(email("beto")));
    }

    @Test
    void theJobActsWithTheLaunchersLivePermissions() {
        api.createUser(admin, "secre");
        grantToUserRole("users:manage");
        grantToUserRole("enrol:manage");
        String secre = api.login("secre", "ClaveUser123");
        String id = launched(secre, "correo;nombre;curso\n" + people(1, 26, "MAT101"), false);

        process();
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid", mat)).isEqualTo(25);
        // a mitad de la carga, quien la lanzó pierde enrol:manage: las filas que lo necesitan fallan
        revokeFromUserRole("enrol:manage");
        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 25).containsEntry("errorRows", 1);
        assertThat(count("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid", mat)).isEqualTo(25);
        assertThat(exists("p26@lote.test")).isFalse();
        assertThat(reportLine(report(admin, id), 27)).isEqualTo("27;p26@lote.test;;ERROR;" + text("import.problem.course-forbidden", "es"));
    }

    @Test
    void withoutUsersManageMidJobNewAccountsFailAndTheJobGoesOn() {
        api.createUser(admin, "secre");
        api.createUser(admin, "beto");
        grantToUserRole("users:manage");
        String secre = api.login("secre", "ClaveUser123");
        String id = launched(secre, "correo;nombre\n" + people(1, 25, "") + email("beto") + ";Beto;\np26@lote.test;Persona 26;\n", false);

        process();
        revokeFromUserRole("users:manage");
        process();

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 25).containsEntry("existingCount", 1)
                .containsEntry("errorRows", 1);
        assertThat(exists("p26@lote.test")).isFalse();
        List<String> lines = report(admin, id);
        assertThat(reportLine(lines, 27)).isEqualTo("27;%s;beto;EXISTENTE;".formatted(email("beto")));
        assertThat(reportLine(lines, 28)).isEqualTo("28;p26@lote.test;;ERROR;" + text("import.problem.users-forbidden", "es"));
    }

    @Test
    void withoutItsLauncherTheJobFails() {
        String id = launched(admin, "correo,nombre\nana@nueva.test,Ana\nmalo,Malo\n", true);
        // la cuenta de quien la lanzó se borró (la clave ajena pone created_by a NULL)
        sql(jdbc -> jdbc.update("UPDATE user_import_job SET created_by = NULL WHERE id = ?::uuid", id));

        process();

        assertThat(job(id)).containsEntry("status", "FAILED").containsEntry("error", "launcher-gone").containsEntry("errorRows", 2);
        assertThat(exists("ana@nueva.test")).isFalse();
        assertThat(reportLine(report(admin, id), 2)).isEqualTo("2;ana@nueva.test;;ERROR;" + text("import.problem.launcher-gone", "es"));
        // ya no está activo: se puede lanzar otra
        assertThat(launch(admin, "correo,nombre\nana@nueva.test,Ana\n", true)).hasStatus(202);
    }

    @Test
    void aSuspendedLauncherStopsTheJob() {
        // otro administrador lanza la carga y luego lo suspenden: deja de actuar en su nombre
        var created = api.post(admin, "/api/tenant/users", """
                {"username":"jane","email":"jane@%s.test","displayName":"Jane","password":"ClaveUser123","locale":"es","sendWelcome":false}"""
                .formatted(t.slug()));
        assertThat(created).hasStatus(201);
        String janeId = TenantApi.json(created, "$.user.id");
        assertThat(api.put(admin, "/api/tenant/users/" + janeId + "/roles", "{\"roles\":[\"admin\"]}")).hasStatusOk();
        String jane = api.login("jane", "ClaveUser123");
        String id = launched(jane, "correo,nombre\nana@nueva.test,Ana\nbeto@nueva.test,Beto\n", false);
        sql(jdbc -> jdbc.update("UPDATE app_user SET status = 'SUSPENDED' WHERE id = ?::uuid", janeId));

        process();

        assertThat(job(id)).containsEntry("status", "FAILED").containsEntry("error", "launcher-gone").containsEntry("errorRows", 2);
        assertThat(exists("ana@nueva.test")).isFalse();
        assertThat(exists("beto@nueva.test")).isFalse();
        assertThat(launch(admin, "correo,nombre\nana@nueva.test,Ana\n", false)).hasStatus(202);
    }

    @Test
    void thePeopleAreProcessedInTheOrderOfThePreviewEvenIfTheirFirstRowIsAnError() {
        // A: su primera fila (línea 2) da error y la segunda (línea 4) es válida; B, con la misma parte local, está en la línea 3.
        // La vista previa ordena por la primera fila de cada persona: A se lleva «ana» y B «ana2»; el trabajo debe decir lo mismo.
        String csv = "correo;nombre;curso\nana@a.org;Ana A;NOEXISTE\nana@b.org;Ana B;\nana@a.org;Ana A;\n";
        List<Map<String, Object>> preview = TenantApi.json(api.postCsv(admin, IMPORTS + "/preview", csv), "$.rows");
        assertThat(preview).extracting(m -> m.get("line"), m -> m.get("username"), m -> m.get("outcome")).containsExactly(
                org.assertj.core.groups.Tuple.tuple(2, "ana", "ERROR"),
                org.assertj.core.groups.Tuple.tuple(3, "ana2", "CREATE"),
                org.assertj.core.groups.Tuple.tuple(4, "ana", "CREATE"));
        String id = launched(admin, csv, false);

        process();

        assertThat(count("SELECT count(*) FROM app_user WHERE username = 'ana' AND email = 'ana@a.org'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM app_user WHERE username = 'ana2' AND email = 'ana@b.org'")).isEqualTo(1);
        List<String> lines = report(admin, id);
        assertThat(reportLine(lines, 3)).isEqualTo("3;ana@b.org;ana2;CREADA;");
        assertThat(reportLine(lines, 4)).isEqualTo("4;ana@a.org;ana;CREADA;");
    }

    @Test
    void welcomesAreQueuedOnlyWhenAskedAndNeverThroughTheTransactionalLane() {
        // una cuenta existente creada sin bienvenida (el alta a mano manda la suya por el carril transaccional)
        TenantContext.runAs(t.tenantId(), () -> accounts.createWithoutPassword(new NewUserWithoutPassword("beto", email("beto"), "Beto", "es")));
        String id = launched(admin, "correo,nombre\nana@nueva.test,Ana\ncarla@nueva.test,Carla\n%s,Beto\n".formatted(email("beto")), true);

        process();

        // nada por el carril transaccional (sin UserCreated): solo la cola, con el trabajo anotado
        assertThat(mails.sent()).isEmpty();
        assertThat(mails.bulk()).isEmpty();
        assertThat(count("SELECT count(*) FROM welcome_queue WHERE job_id = ?::uuid AND status = 'PENDING'", id)).isEqualTo(2);
        assertThat(job(id)).containsEntry("welcomesQueued", 2).containsEntry("welcomesDelivered", 0).containsEntry("welcomesFailed", 0);

        TenantContext.runAs(t.tenantId(), () -> welcomes.deliver());
        assertThat(mails.bulk()).hasSize(2);
        // lo del carril masivo también queda en sent(): nada salió por otro camino
        assertThat(mails.sent()).hasSize(2);
        assertThat(job(id)).containsEntry("welcomesQueued", 2).containsEntry("welcomesDelivered", 2);

        // sin pedirla, ninguna bienvenida
        String quiet = launched(admin, "correo,nombre\ndani@nueva.test,Dani\n", false);
        process();
        assertThat(exists("dani@nueva.test")).isTrue();
        assertThat(count("SELECT count(*) FROM welcome_queue WHERE job_id = ?::uuid", quiet)).isZero();
        assertThat(job(quiet)).containsEntry("welcomesQueued", 0);
        assertThat(mails.sent()).hasSize(2);
    }

    @Test
    void theReportIsACsvInTheLaunchersLanguage() {
        var created = api.post(admin, "/api/tenant/users", """
                {"username":"jane","email":"jane@%s.test","displayName":"Jane","password":"ClaveUser123","locale":"en","sendWelcome":false}"""
                .formatted(t.slug()));
        assertThat(created).hasStatus(201);
        assertThat(api.put(admin, "/api/tenant/users/" + TenantApi.json(created, "$.user.id") + "/roles", "{\"roles\":[\"admin\"]}")).hasStatusOk();
        String jane = api.login("jane", "ClaveUser123");
        String csv = "correo;nombre;cohorte\nana@nueva.test;Ana;\n%s;Jane;\nbeto@nueva.test;\"Beto; con punto y coma\";NOEXISTE\n"
                .formatted(email("jane"));
        String id = launched(jane, csv, false);
        process();

        MvcTestResult r = api.get(admin, IMPORTS + "/" + id + "/report");
        assertThat(r).hasStatusOk().hasContentType("text/csv;charset=UTF-8");
        assertThat(r.getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"import-%s.csv\"".formatted(LocalDate.now(ZoneOffset.UTC)));
        // en el idioma de quien la lanzó, aunque la descargue otro administrador
        List<String> lines = report(admin, id);
        assertThat(lines).containsExactly(
                "line;email;username;result;reason",
                "2;ana@nueva.test;ana;CREATED;",
                "3;%s;jane;EXISTING;".formatted(email("jane")),
                "4;beto@nueva.test;;ERROR;" + text("import.problem.cohort-not-found", "en"));
        assertThat(text("import.problem.cohort-not-found", "en")).isNotEqualTo(text("import.problem.cohort-not-found", "es"));
    }

    @Test
    void usernameCollisionsGetDistinctUsernamesInTheJob() {
        api.createUser(admin, "ana");
        // la última línea abre comillas que nunca se cierran: un error de lectura, que nunca queda pendiente
        String id = launched(admin, "correo;nombre\nana@a.org;Ana A\nana@b.org;Ana B\n\"roto@x.org;Sin cerrar\n", false);
        assertThat(count("SELECT count(*) FROM user_import_row WHERE job_id = ?::uuid AND status = 'PENDING'", id)).isEqualTo(2);

        process();

        assertThat(count("SELECT count(*) FROM app_user WHERE username = 'ana2' AND email = 'ana@a.org'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM app_user WHERE username = 'ana3' AND email = 'ana@b.org'")).isEqualTo(1);
        List<String> lines = report(admin, id);
        assertThat(reportLine(lines, 2)).isEqualTo("2;ana@a.org;ana2;CREADA;");
        assertThat(reportLine(lines, 3)).isEqualTo("3;ana@b.org;ana3;CREADA;");
        assertThat(reportLine(lines, 4)).isEqualTo("4;;;ERROR;" + text("import.problem.parse-error", "es"));
        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("createdCount", 2).containsEntry("errorRows", 1);
    }

    @Test
    void theReportNeutralisesFormulasAndQuotesSeparators() {
        String csv = """
                correo;nombre;usuario
                =1+2@x.org;Fórmula;
                "a;b@x.org";Punto y coma;-ana
                +34@x.org;Más;
                @at@x.org;Arroba;
                """;
        String id = launched(admin, csv, false);
        process();

        List<String> lines = report(admin, id);
        assertThat(reportLine(lines, 2)).isEqualTo("2;'=1+2@x.org;1.2;CREADA;");
        assertThat(reportLine(lines, 3)).isEqualTo("3;\"a;b@x.org\";'-ana;CREADA;");
        assertThat(reportLine(lines, 4)).isEqualTo("4;'+34@x.org;341;CREADA;");
        assertThat(reportLine(lines, 5)).isEqualTo("5;'@at@x.org;;ERROR;" + text("import.problem.email-invalid", "es"));
    }

    @Test
    void finishedJobsAreCleanedAfterThirtyDays() {
        String recent = launched(admin, "correo,nombre\nana@nueva.test,Ana\n", false);
        process();
        UUID old = UUID.randomUUID();
        UUID oldActive = UUID.randomUUID();
        sql(jdbc -> {
            jdbc.update("""
                    INSERT INTO user_import_job (id, tenant_id, status, send_welcome, created_at, finished_at)
                    VALUES (?, ?, 'COMPLETED', false, now() - interval '31 days', now() - interval '31 days')""", old, t.tenantId());
            jdbc.update("""
                    INSERT INTO user_import_row (id, tenant_id, job_id, line, email_key, payload, status)
                    VALUES (gen_random_uuid(), ?, ?, 2, 'x@x.org', '{}'::jsonb, 'DONE')""", t.tenantId(), old);
            return jdbc.update("""
                    INSERT INTO user_import_job (id, tenant_id, status, send_welcome, created_at)
                    VALUES (?, ?, 'RUNNING', false, now() - interval '40 days')""", oldActive, t.tenantId());
        });

        // la lista: los de los últimos 30 días y el que sigue activo, más recientes primero
        List<String> listed = TenantApi.json(api.get(admin, IMPORTS), "$[*].id");
        assertThat(listed).containsExactly(recent, oldActive.toString());

        int deleted = TenantContext.runAs(t.tenantId(), () -> jobs.cleanup());

        assertThat(deleted).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM user_import_job WHERE id = ?", old)).isZero();
        assertThat(count("SELECT count(*) FROM user_import_row WHERE job_id = ?", old)).isZero();
        assertThat(count("SELECT count(*) FROM user_import_job WHERE id IN (?::uuid, ?)", recent, oldActive)).isEqualTo(2);
    }

    @Test
    void withoutUsersManageIs403() {
        String id = launched(admin, "correo,nombre\nana@nueva.test,Ana\n", false);
        api.createUser(admin, "alumno");
        String alumno = api.login("alumno", "ClaveUser123");

        assertThat(launch(alumno, "correo,nombre\nbeto@x.org,Beto\n", false)).hasStatus(403);
        assertThat(api.get(alumno, IMPORTS)).hasStatus(403);
        assertThat(api.get(alumno, IMPORTS + "/" + id)).hasStatus(403);
        assertThat(api.get(alumno, IMPORTS + "/" + id + "/report")).hasStatus(403);
    }

    @Test
    void everyJobProblemHasItsTextInBothLanguages() {
        for (String lang : List.of("es", "en")) {
            for (String p : UserImportJobs.PROBLEMS) assertThat(text("import.problem." + p, lang)).as(p).isNotBlank();
            assertThat(text("import.file.no-valid-rows", lang)).isNotBlank();
        }
    }
}
