package cloud.aulasvirtuales.lms.scorm.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormAttemptFinished;
import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.scorm.internal.ContentTokens;
import cloud.aulasvirtuales.lms.scorm.internal.ContentTokens.Claims;
import cloud.aulasvirtuales.lms.scorm.internal.ScormProperties;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TenantDomainTestData;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El lanzamiento (spec §6, ★ decisiones 2, 3 y 9): el token firmado con el origen del aula, crear o retomar el intento, la revisión tras
 * terminar o cerrar, la vista previa del personal sin filas, los 409 de la ventana y del paquete, y dos lanzamientos a la vez.
 */
@RecordApplicationEvents
class LaunchControllerTest extends ScormFixtures {

    @Autowired ScormProperties props;
    @Autowired ApplicationEvents events;

    TenantDomainTestData domains;

    @AfterEach
    void dropDomains() {
        if (domains != null) domains.deleteAll();
    }

    // ------------------------------------------------------------------ ayudas

    private static void assertCode(MvcTestResult r, int status, String code) {
        assertThat(r).as(TenantApi.body(r)).hasStatus(status);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo(code);
    }

    private static String token(MvcTestResult r) {
        String url = TenantApi.json(r, "$.playerUrl");
        return url.substring(url.indexOf("/player/") + "/player/".length());
    }

    private Claims claims(MvcTestResult r) {
        return ContentTokens.verify(props.signingKey(), token(r), Instant.now().getEpochSecond()).orElseThrow();
    }

    private static String cmi(MvcTestResult r, String sco, String element) {
        return TenantApi.json(r, "$.scos['" + sco + "'].cmi['" + element + "']");
    }

    private int attempts(String itemId) {
        return rows("SELECT count(*) FROM scorm_attempt WHERE item_id = ?::uuid", itemId);
    }

    /** Termina el intento: el único módulo de {@code una-12-sin-maestria} queda completado. */
    private void finish(String token, String itemId, MvcTestResult launch) {
        String sco = TenantApi.json(launch, "$.startScoId");
        int seq = TenantApi.<Integer>json(launch, "$.scos['" + sco + "'].seq") + 1;
        var r = committed(token, itemId, TenantApi.json(launch, "$.attemptId"), sco, seq, "{\"cmi.core.lesson_status\":\"completed\"}");
        assertThat(TenantApi.<Boolean>json(r, "$.attemptFinished")).isTrue();
    }

    private boolean completed(String token, String itemId) {
        List<Boolean> done = TenantApi.json(api.get(token, "/api/tenant/courses/" + courseId + "/progress"),
                "$.items[?(@.itemId=='" + itemId + "')].completed");
        return !done.isEmpty() && done.getFirst();
    }

    // ------------------------------------------------------------------ crear y retomar

    @Test
    void firstLaunchCreatesAttemptOneWithTheCurrentPackage() {
        String item = playableActivity("Inducción", "una-12");
        String pkg = currentPackage(item);
        String sco = scoId(pkg, "I1");
        Instant before = Instant.now();

        var r = launched(student, item);
        assertThat(TenantApi.<String>json(r, "$.mode")).isEqualTo("NORMAL");
        assertThat(TenantApi.<Integer>json(r, "$.attemptNumber")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.version")).isEqualTo("1.2");
        assertThat(TenantApi.<String>json(r, "$.playerUrl")).startsWith(props.contentBaseUrl() + "/player/v1.");
        assertThat(TenantApi.<String>json(r, "$.contentOrigin")).isEqualTo("http://localhost:8080");
        assertThat(TenantApi.<String>json(r, "$.startScoId")).isEqualTo(sco);

        Claims c = claims(r);
        assertThat(c.tenantId()).isEqualTo(t.tenantId());
        assertThat(c.packageId()).hasToString(pkg);
        assertThat(c.userId()).isEqualTo(studentId);
        assertThat(c.origin()).isEqualTo("https://" + t.host());
        assertThat(c.exp()).isBetween(before.plus(props.tokenTtl()).getEpochSecond() - 1, Instant.now().plus(props.tokenTtl()).getEpochSecond());
        assertThat(Instant.parse(TenantApi.json(r, "$.expiresAt"))).isEqualTo(Instant.ofEpochSecond(c.exp()));

        String attempt = TenantApi.json(r, "$.attemptId");
        assertThat(tenantQuery(String.class, "SELECT package_id::text FROM scorm_attempt WHERE id = ?::uuid", attempt)).isEqualTo(pkg);
        assertThat(tenantQuery(Integer.class, "SELECT number FROM scorm_attempt WHERE id = ?::uuid", attempt)).isEqualTo(1);
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE id = ?::uuid AND last_launch_at IS NOT NULL AND finished_at IS NULL",
                attempt)).isEqualTo(1);

        // El índice y el estado del módulo, y el CMI con lo que gestiona la plataforma.
        assertThat(TenantApi.<List<String>>json(r, "$.toc[*].id")).containsExactly(sco);
        assertThat(TenantApi.<String>json(r, "$.toc[0].kind")).isEqualTo("SCO");
        assertThat(TenantApi.<String>json(r, "$.toc[0].launchPath")).isEqualTo("index.html");
        assertThat(TenantApi.<String>json(r, "$.toc[0].title")).isEqualTo("Lección única");
        assertThat(TenantApi.<Integer>json(r, "$.scos['" + sco + "'].seq")).isZero();
        assertThat(TenantApi.<String>json(r, "$.scos['" + sco + "'].status")).isEqualTo("NOT_STARTED");
        assertThat(cmi(r, sco, "cmi.core.entry")).isEqualTo("ab-initio");
        assertThat(cmi(r, sco, "cmi.core.lesson_mode")).isEqualTo("normal");
        assertThat(cmi(r, sco, "cmi.core.credit")).isEqualTo("credit");
        assertThat(cmi(r, sco, "cmi.core.student_id")).isEqualTo(studentId.toString());
        assertThat(cmi(r, sco, "cmi.core.student_name")).isEqualTo("Usuario alumna");
        assertThat(cmi(r, sco, "cmi.core.total_time")).isEqualTo("0000:00:00");
        assertThat(cmi(r, sco, "cmi.student_data.mastery_score")).isEqualTo("80");
        assertThat(cmi(r, sco, "cmi.launch_data")).isEqualTo("modo=a");

        // /me lo cuenta.
        var me = me(student, item);
        assertThat(me).as(TenantApi.body(me)).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(me, "$.available")).isTrue();
        assertThat(TenantApi.<String>json(me, "$.window")).isEqualTo("OPEN");
        assertThat(TenantApi.<Integer>json(me, "$.attemptsUsed")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(me, "$.attemptsAllowed")).isEqualTo(1);
        assertThat(TenantApi.<Boolean>json(me, "$.inProgress")).isTrue();
        assertThat(TenantApi.<Boolean>json(me, "$.canStartNew")).isFalse();
        assertThat(TenantApi.<String>json(me, "$.packageStatus")).isEqualTo("READY");
        assertThat(TenantApi.<Boolean>json(me, "$.attempts[0].finished")).isFalse();
    }

    @Test
    void relaunchResumesTheSameAttemptWithSavedCmi() {
        String item = playableActivity("Inducción", "una-12");
        var first = launched(student, item);
        String attempt = TenantApi.json(first, "$.attemptId");
        String sco = TenantApi.json(first, "$.startScoId");
        committed(student, item, attempt, sco, 1, "{\"cmi.core.lesson_status\":\"incomplete\",\"cmi.core.lesson_location\":\"p3\","
                + "\"cmi.core.exit\":\"suspend\",\"cmi.suspend_data\":\"estado\"}");

        var again = launched(student, item);
        assertThat(TenantApi.<String>json(again, "$.attemptId")).isEqualTo(attempt);
        assertThat(TenantApi.<String>json(again, "$.mode")).isEqualTo("NORMAL");
        assertThat(TenantApi.<Integer>json(again, "$.scos['" + sco + "'].seq")).isEqualTo(1);
        assertThat(TenantApi.<String>json(again, "$.scos['" + sco + "'].status")).isEqualTo("IN_PROGRESS");
        assertThat(cmi(again, sco, "cmi.core.entry")).isEqualTo("resume");
        assertThat(cmi(again, sco, "cmi.core.lesson_location")).isEqualTo("p3");
        assertThat(cmi(again, sco, "cmi.suspend_data")).isEqualTo("estado");
        assertThat(TenantApi.<String>json(again, "$.startScoId")).isEqualTo(sco);
        assertThat(attempts(item)).isEqualTo(1);

        // Pedir un intento nuevo con uno sin terminar también lo retoma.
        assertThat(TenantApi.<String>json(launch(student, item, true), "$.attemptId")).isEqualTo(attempt);
        assertThat(attempts(item)).isEqualTo(1);
    }

    @Test
    void startScoIsTheLastChangedOrTheFirstLaunchable() {
        String item = playableActivity("Anidado", "varios-12-anidado");
        var r = launched(student, item);
        String pkg = currentPackage(item);
        // El primero con inicio en preorden (la unidad U1 es una carpeta).
        assertThat(TenantApi.<String>json(r, "$.startScoId")).isEqualTo(scoId(pkg, "I1"));
        assertThat(TenantApi.<List<String>>json(r, "$.toc[*].kind")).containsExactly("FOLDER", "SCO", "SCO", "ASSET");
        assertThat(TenantApi.<List<String>>json(r, "$.toc[?(@.kind=='FOLDER')].launchPath")).isEmpty();
        assertThat(TenantApi.<List<String>>json(r, "$.toc[*].launchPath")).containsExactly("u1/a.html?x=1", "u1/b.html?p=2", "glosario.html");
        assertThat(TenantApi.<String>json(r, "$.toc[1].parentId")).isEqualTo(scoId(pkg, "U1"));
        assertThat(TenantApi.<Map<String, Object>>json(r, "$.scos")).containsOnlyKeys(scoId(pkg, "I1"), scoId(pkg, "I2"));

        committed(student, item, TenantApi.json(r, "$.attemptId"), scoId(pkg, "I2"), 1, "{\"cmi.core.lesson_status\":\"incomplete\"}");
        assertThat(TenantApi.<String>json(launched(student, item), "$.startScoId")).isEqualTo(scoId(pkg, "I2"));
    }

    @Test
    void newAttemptOnlyAfterFinishingAndWithAttemptsLeft() {
        String item = playableActivity("Inducción", "una-12-sin-maestria");
        configure(item, "{\"maxAttempts\":2}");
        var first = launched(student, item);
        String a1 = TenantApi.json(first, "$.attemptId");
        finish(student, item, first);

        // Sin pedir intento nuevo, el último terminado se abre en revisión (★ decisión 2).
        var review = launched(student, item);
        assertThat(TenantApi.<String>json(review, "$.mode")).isEqualTo("REVIEW");
        assertThat(TenantApi.<String>json(review, "$.attemptId")).isEqualTo(a1);
        String sco = TenantApi.json(review, "$.startScoId");
        assertThat(cmi(review, sco, "cmi.core.lesson_mode")).isEqualTo("review");
        assertThat(cmi(review, sco, "cmi.core.credit")).isEqualTo("no-credit");
        assertThat(TenantApi.<String>json(review, "$.scos['" + sco + "'].status")).isEqualTo("COMPLETED");
        assertThat(TenantApi.<Boolean>json(me(student, item), "$.canStartNew")).isTrue();

        var second = launch(student, item, true);
        assertThat(second).as(TenantApi.body(second)).hasStatusOk();
        assertThat(TenantApi.<String>json(second, "$.mode")).isEqualTo("NORMAL");
        assertThat(TenantApi.<Integer>json(second, "$.attemptNumber")).isEqualTo(2);
        assertThat(TenantApi.<String>json(second, "$.attemptId")).isNotEqualTo(a1);
        assertThat(cmi(second, sco, "cmi.core.entry")).as("intento nuevo, módulo sin estado").isEqualTo("ab-initio");
        finish(student, item, second);

        assertCode(launch(student, item, true), 409, "SCORM_NO_ATTEMPTS_LEFT");
        assertThat(TenantApi.<Integer>json(launched(student, item), "$.attemptNumber")).as("revisión del último").isEqualTo(2);
        var me = me(student, item);
        assertThat(TenantApi.<Integer>json(me, "$.attemptsUsed")).isEqualTo(2);
        assertThat(TenantApi.<Boolean>json(me, "$.canStartNew")).isFalse();
        assertThat(TenantApi.<List<Integer>>json(me, "$.attempts[*].number")).containsExactly(1, 2);
        assertThat(TenantApi.<List<Boolean>>json(me, "$.attempts[*].finished")).containsExactly(true, true);
        assertThat(attempts(item)).isEqualTo(2);
    }

    @Test
    void unlimitedAttempts() {
        String item = playableActivity("Inducción", "una-12-sin-maestria");
        configure(item, "{\"maxAttempts\":null}");
        for (int n = 1; n <= 4; n++) {
            var r = launch(student, item, true);
            assertThat(r).as(TenantApi.body(r)).hasStatusOk();
            assertThat(TenantApi.<Integer>json(r, "$.attemptNumber")).isEqualTo(n);
            finish(student, item, r);
        }
        var me = me(student, item);
        assertThat(TenantApi.<Object>json(me, "$.attemptsAllowed")).isNull();
        assertThat(TenantApi.<Boolean>json(me, "$.canStartNew")).isTrue();
    }

    // ------------------------------------------------------------------ ventana y curso

    @Test
    void notOpenYetIs409() {
        String item = playableActivity("Inducción", "una-12");
        configure(item, "{\"openAt\":\"%s\"}".formatted(Instant.now().plus(1, ChronoUnit.DAYS)));
        assertCode(launch(student, item, false), 409, "SCORM_NOT_OPEN");
        assertThat(attempts(item)).isZero();
        assertThat(TenantApi.<String>json(me(student, item), "$.window")).isEqualTo("NOT_OPEN");
        // El personal sí puede verla en vista previa.
        assertThat(TenantApi.<String>json(launched(teacher, item), "$.mode")).isEqualTo("PREVIEW");
    }

    @Test
    void afterCloseIsReviewOnly() {
        String item = playableActivity("Inducción", "una-12");
        var first = launched(student, item);
        String attempt = TenantApi.json(first, "$.attemptId");
        configure(item, "{\"openAt\":\"%s\",\"closeAt\":\"%s\"}"
                .formatted(Instant.now().minus(2, ChronoUnit.HOURS), Instant.now().minus(1, ChronoUnit.HOURS)));

        var r = launched(student, item);
        assertThat(TenantApi.<String>json(r, "$.mode")).isEqualTo("REVIEW");
        assertThat(TenantApi.<String>json(r, "$.attemptId")).as("el intento sin terminar, en revisión").isEqualTo(attempt);
        assertThat(cmi(r, TenantApi.json(r, "$.startScoId"), "cmi.core.credit")).isEqualTo("no-credit");
        assertThat(TenantApi.<String>json(launch(student, item, true), "$.mode")).as("newAttempt retoma el sin terminar").isEqualTo("REVIEW");
        assertThat(TenantApi.<String>json(me(student, item), "$.window")).isEqualTo("CLOSED");
        assertThat(attempts(item)).isEqualTo(1);
    }

    @Test
    void afterCloseWithoutAttemptsIs409() {
        String item = playableActivity("Inducción", "una-12");
        configure(item, "{\"openAt\":\"%s\",\"closeAt\":\"%s\"}"
                .formatted(Instant.now().minus(2, ChronoUnit.HOURS), Instant.now().minus(1, ChronoUnit.HOURS)));
        assertCode(launch(student, item, false), 409, "SCORM_NOT_OPEN");
        assertThat(attempts(item)).isZero();
    }

    @Test
    void readOnlyCourseLaunchesInReview() {
        String item = playableActivity("Inducción", "una-12");
        String other = playableActivity("Otra", "una-12");
        String attempt = TenantApi.json(launched(student, item), "$.attemptId");
        closeCoursePeriod();

        var r = launched(student, item);
        assertThat(TenantApi.<String>json(r, "$.mode")).isEqualTo("REVIEW");
        assertThat(TenantApi.<String>json(r, "$.attemptId")).isEqualTo(attempt);
        // Sin intentos, no se puede crear el primero.
        assertCode(launch(student, other, false), 409, "COURSE_READ_ONLY");
        assertThat(attempts(other)).isZero();
    }

    // ------------------------------------------------------------------ paquete y disponibilidad

    @Test
    void packageNotReadyIs409() {
        String item = newScorm("Sin paquete");
        publish(item);
        assertCode(launch(student, item, false), 409, "SCORM_NOT_READY");
        assertCode(launch(teacher, item, false), 409, "SCORM_NOT_READY");
        assertThat(TenantApi.<Object>json(me(student, item), "$.packageStatus")).isNull();

        String processing = upload(item, cloud.aulasvirtuales.lms.scorm.ScormTestZips.zip("una-12"));
        assertThat(packageStatus(processing)).isEqualTo("PROCESSING");
        assertCode(launch(student, item, false), 409, "SCORM_NOT_READY");
        assertThat(TenantApi.<String>json(me(student, item), "$.packageStatus")).isEqualTo("PROCESSING");
        assertThat(TenantApi.<Boolean>json(me(student, item), "$.canStartNew")).isFalse();
        assertThat(attempts(item)).isZero();
    }

    /** Sin la base del contenido ni la clave, nadie lanza: la actividad dice «El contenido SCORM no está disponible». */
    @Nested
    @TestPropertySource(properties = {"app.scorm.content-base-url=", "app.scorm.signing-key="})
    class WithoutContentOrigin {

        @Test
        void unavailableWhenContentIsNotConfigured() {
            // Sin SCORM configurado no se crean actividades por la API: el ítem y su actividad van por SQL y se publican por la API.
            String section = section(courseId);
            UUID item = UUID.randomUUID();
            tenantSql(j -> {
                j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, block) "
                        + "VALUES (?, ?, ?::uuid, ?::uuid, 'SCORM', 'Paquete', 0, 'RESOURCES')", item, t.tenantId(), courseId, section);
                j.update("INSERT INTO scorm_activity(item_id, tenant_id) VALUES (?, ?)", item, t.tenantId());
            });
            publish(item.toString());

            assertCode(launch(student, item.toString(), false), 409, "SCORM_UNAVAILABLE");
            assertCode(launch(teacher, item.toString(), false), 409, "SCORM_UNAVAILABLE");
            var me = me(student, item.toString());
            assertThat(me).as(TenantApi.body(me)).hasStatusOk();
            assertThat(TenantApi.<Boolean>json(me, "$.available")).isFalse();
            assertThat(TenantApi.<Boolean>json(me, "$.canStartNew")).isFalse();
        }
    }

    // ------------------------------------------------------------------ personal y permisos

    @Test
    void staffPreviewCreatesNothing() {
        String item = readyActivity("Borrador", "una-12");   // sin publicar: el personal la ve igual
        var r = launched(teacher, item);
        assertThat(TenantApi.<String>json(r, "$.mode")).isEqualTo("PREVIEW");
        assertThat(TenantApi.body(r)).doesNotContain("attemptId", "attemptNumber");
        String sco = TenantApi.json(r, "$.startScoId");
        assertThat(cmi(r, sco, "cmi.core.lesson_mode")).isEqualTo("browse");
        assertThat(cmi(r, sco, "cmi.core.credit")).isEqualTo("no-credit");
        assertThat(cmi(r, sco, "cmi.core.entry")).isEqualTo("ab-initio");
        assertThat(cmi(r, sco, "cmi.core.student_id")).isEqualTo(teacherId.toString());
        assertThat(TenantApi.<String>json(r, "$.scos['" + sco + "'].status")).isEqualTo("NOT_STARTED");
        assertThat(claims(r).userId()).isEqualTo(teacherId);
        assertThat(claims(r).packageId()).hasToString(currentPackage(item));

        // Con newAttempt, tampoco; y la administradora igual.
        assertThat(TenantApi.<String>json(launch(teacher, item, true), "$.mode")).isEqualTo("PREVIEW");
        assertThat(TenantApi.<String>json(launched(admin, item), "$.mode")).isEqualTo("PREVIEW");
        assertThat(rows("SELECT count(*) FROM scorm_attempt")).isZero();
        assertThat(rows("SELECT count(*) FROM scorm_track")).isZero();
        assertThat(me(teacher, item)).as("/me es del estudiante").hasStatus(403);
    }

    @Test
    void nonEnrolledIs403() {
        String item = playableActivity("Inducción", "una-12");
        assertCode(launch(outsider, item, false), 403, "FORBIDDEN");
        assertCode(me(outsider, item), 403, "FORBIDDEN");
        assertThat(attempts(item)).isZero();
    }

    @Test
    void hiddenItemIs404() {
        String item = readyActivity("Borrador", "una-12");
        assertCode(launch(student, item, false), 404, "NOT_FOUND");
        assertCode(me(student, item), 404, "NOT_FOUND");
        // Un ítem de otro curso por la ruta de este, o uno que no existe: 404 también.
        assertCode(launch(student, UUID.randomUUID().toString(), false), 404, "NOT_FOUND");
        assertCode(launch(teacher, UUID.randomUUID().toString(), false), 404, "NOT_FOUND");
        assertThat(attempts(item)).isZero();
    }

    @Test
    void originIsTheTenantHostSigned() {
        String item = playableActivity("Inducción", "una-12");
        assertThat(claims(launched(student, item)).origin()).isEqualTo("https://" + t.host());

        domains = new TenantDomainTestData(dataSource);
        String custom = TenantDomainTestData.randomHost("scorm");
        domains.insert(t.tenantId(), custom, "CUSTOM", "VERIFIED");
        TenantApi onCustom = new TenantApi(mvc, custom);
        String token = onCustom.login("alumna", "ClaveUser123");
        var r = onCustom.post(token, scorm(item) + "/launch", "{}");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(claims(r).origin()).isEqualTo("https://" + custom);
        assertThat(attempts(item)).as("el mismo intento, otro origen").isEqualTo(1);
    }

    // ------------------------------------------------------------------ concurrencia, completado y paquetes sin módulos

    @Test
    void twoConcurrentLaunchesCreateOneAttempt() throws Exception {
        String item = playableActivity("Inducción", "una-12");
        int callers = 4;
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<MvcTestResult>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return launch(student, item, false);
                }));
            }
            go.countDown();
            Set<String> ids = new HashSet<>();
            for (Future<MvcTestResult> f : futures) {
                MvcTestResult r = f.get();
                assertThat(r).as(TenantApi.body(r)).hasStatusOk();
                ids.add(TenantApi.json(r, "$.attemptId"));
            }
            assertThat(ids).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(attempts(item)).isEqualTo(1);
    }

    @Test
    void firstLaunchRuleMarksTheItemOnTheFirstAttempt() {
        String all = playableActivity("Todos", "una-12");
        launched(student, all);
        assertThat(completed(student, all)).as("ALL_SCOS: lanzar no basta").isFalse();

        String first = playableActivity("Primero", "una-12");
        configure(first, "{\"completion\":\"FIRST_LAUNCH\"}");
        launched(student, first);
        assertThat(completed(student, first)).isTrue();
    }

    @Test
    void assetOnlyPackageFinishesAtLaunch() {
        String item = playableActivity("Lectura", "solo-recursos");
        var r = launched(student, item);
        String attempt = TenantApi.json(r, "$.attemptId");
        assertThat(TenantApi.<String>json(r, "$.mode")).isEqualTo("NORMAL");
        assertThat(TenantApi.<Map<String, Object>>json(r, "$.scos")).isEmpty();
        assertThat(TenantApi.<List<String>>json(r, "$.toc[*].kind")).containsExactly("ASSET");
        assertThat(TenantApi.<String>json(r, "$.startScoId")).isEqualTo(currentSco(item, "I1"));
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE id = ?::uuid AND finished_at IS NOT NULL", attempt)).isEqualTo(1);
        assertThat(events.stream(ScormAttemptFinished.class).filter(e -> e.attemptId().toString().equals(attempt))).hasSize(1);
        assertThat(completed(student, item)).isTrue();
        var me = me(student, item);
        assertThat(TenantApi.<Number>json(me, "$.grade").doubleValue()).as("terminado sin puntaje: la nota máxima").isEqualTo(10.0);
        assertThat(TenantApi.<Boolean>json(me, "$.attempts[0].finished")).isTrue();
    }
}
