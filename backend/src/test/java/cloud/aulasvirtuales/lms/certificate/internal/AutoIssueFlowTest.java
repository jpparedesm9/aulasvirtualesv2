package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Emisión automática (spec frente C §4.6): solo un acto sobre la persona la encola (completar, entregar, ser calificada, entrar a una
 * sesión, recibir el visto bueno, vencer el cierre de una tarea suya); un cambio del personal nunca. Los trabajos se llaman directamente
 * bajo el {@code TenantContext}, como haría el planificador.
 */
@Import(TemplateFlowTest.MemoryStorage.class)
class AutoIssueFlowTest extends CertificateFlowSupport {

    @MockitoSpyBean Assets assets;
    @Autowired CertificateJobs jobs;
    @Autowired DataSource dataSource;
    @Autowired ApplicationEventPublisher publisher;
    @Autowired CertificateTriggers triggers;
    @Autowired PlatformTransactionManager txm;

    <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    long queued() { return sql(j -> j.queryForObject("SELECT count(*) FROM certificate_check", Long.class)); }

    List<Map<String, Object>> certificates(String userId) {
        return sql(j -> j.queryForList("SELECT type, status, code, manual, issued_by FROM certificate WHERE user_id = ?::uuid ORDER BY issued_at",
                userId));
    }

    long allCertificates() { return sql(j -> j.queryForObject("SELECT count(*) FROM certificate", Long.class)); }

    long notices() {
        return sql(j -> j.queryForObject("SELECT count(*) FROM notification WHERE type = 'certificate.issued'", Long.class));
    }

    int process() { return TenantContext.runAs(t.tenantId(), () -> jobs.processChecks(100)); }

    int sweep(Instant now) { return TenantContext.runAs(t.tenantId(), () -> jobs.sweepClosedAssignments(now)); }

    void complete(String token, String itemId) {
        assertThat(api.post(token, base() + "/items/" + itemId + "/progress/complete", "{}")).hasStatusOk();
    }

    void required(String itemId, boolean required) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/required-for-certificate", "{\"required\":%s}".formatted(required)))
                .hasStatusOk();
    }

    String student(String username) {
        String id = api.createUser(admin, username);
        enrol(id, "student", false);
        return id;
    }

    void submit(String token, String assignment) {
        assertThat(api.put(token, base() + "/assignments/" + assignment + "/submission",
                "{\"text\":\"Mi trabajo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
    }

    void grade(String assignment, String userId, int points) {
        assertThat(api.put(teacher, base() + "/assignments/" + assignment + "/submissions/" + userId + "/grade",
                "{\"points\":%d}".formatted(points))).hasStatusOk();
    }

    void endorse(String userId) {
        assertThat(api.put(teacher, certificate() + "/endorsements", "{\"userIds\":[\"%s\"],\"endorsed\":true}".formatted(userId)))
                .hasStatusOk();
    }

    @Test
    void completingTheLastItemIssues() {
        String reading = link("Lectura");
        String glossary = link("Glosario");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();

        complete(student, reading);
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(queued()).isZero();
        assertThat(certificates(studentId)).isEmpty();

        complete(student, glossary);
        assertThat(queued()).isEqualTo(1);
        assertThat(process()).isEqualTo(1);
        assertThat(queued()).isZero();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c)
                .containsEntry("type", "PARTICIPATION").containsEntry("status", "VALID").containsEntry("manual", false)
                .containsEntry("issued_by", null));
        assertThat(notices()).isEqualTo(1);
        // otra vuelta sin actos no hace nada
        assertThat(process()).isZero();
        assertThat(allCertificates()).isEqualTo(1);
    }

    @Test
    void staffChangesNeverIssue() {
        String reading = link("Lectura");
        String glossary = link("Glosario");
        String extra = link("Extra");
        String annex = link("Anexo");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);
        complete(student, glossary);
        process();
        assertThat(queued()).isZero();

        // el personal quita la marca «obligatorio», despublica otro ítem y cambia la configuración: la alumna pasa a cumplir sin un acto suyo
        required(extra, false);
        publication("items", annex, "{\"status\":\"DRAFT\"}");
        assertThat(configure(teacher, settings(true, false, 50, 80, false))).hasStatusOk();
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson()
                .extractingPath("$.rows[0].participation").isEqualTo("QUALIFIED");
        assertThat(queued()).isZero();
        assertThat(process()).isZero();
        assertThat(certificates(studentId)).isEmpty();
        assertThat(notices()).isZero();

        // «Emitir a todos los que cumplen» sí la alcanza
        var r = api.post(teacher, certificate() + "/orders", "{\"kind\":\"ISSUE_QUALIFIED\"}");
        assertThat(r).hasStatus(202);
        TenantContext.runAs(t.tenantId(), () -> jobs.processOrders(50));
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c).containsEntry("status", "VALID"));
    }

    @Test
    void activationDoesNotMassIssue() {
        List<String> people = qualifiedBeforeActivation();
        assertThat(people).hasSize(3);
        assertThat(queued()).isZero();
        assertThat(process()).isZero();
        assertThat(allCertificates()).isZero();
        assertThat(notices()).isZero();
    }

    @Test
    void alreadyQualifiedPersonActsAndGetsIt() {
        qualifiedBeforeActivation();
        String optional = link("Lectura opcional");
        required(optional, false);
        assertThat(queued()).isZero();

        complete(student, optional);
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c).containsEntry("type", "PARTICIPATION"));
        // los otros dos siguen en «Cumple», sin certificado
        assertThat(allCertificates()).isEqualTo(1);
        assertThat(notices()).isEqualTo(1);
    }

    /** La alumna y dos más completan todo con el certificado apagado (no encola) y luego se activa la participación. */
    private List<String> qualifiedBeforeActivation() {
        String reading = link("Lectura");
        String beto = student("beto");
        String carla = student("carla");
        for (String person : List.of("alumna", "beto", "carla")) complete(api.login(person, "ClaveUser123"), reading);
        assertThat(queued()).isZero();
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(api.get(teacher, certificate() + "/participants?state=qualified")).hasStatusOk().bodyJson()
                .extractingPath("$.rows.length()").isEqualTo(3);
        return List.of(studentId, beto, carla);
    }

    @Test
    void gradingTriggersApproval() {
        String essay = assignment("Ensayo");
        String quiz = assignment("Quiz");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submit(student, essay);
        submit(student, quiz);
        grade(essay, studentId, 9);
        process();
        assertThat(certificates(studentId)).isEmpty();

        grade(quiz, studentId, 6);   // 15 de 20 = 75 %
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c)
                .containsEntry("type", "APPROVAL").containsEntry("status", "VALID"));
    }

    /** Ruling 11: la tarea obligatoria cerrada sin entrega cuenta 0 y la aprobación queda resuelta; el barrido es el acto. */
    @Test
    void closedWithoutSubmissionTriggers() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String essay = assignment("Ensayo");
        assignment("Quiz", 1, now.plus(1, ChronoUnit.HOURS));
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        assertThat(sweep(now)).isZero();   // primer uso: empieza a contar desde ahora
        submit(student, essay);
        grade(essay, studentId, 10);
        process();
        assertThat(certificates(studentId)).isEmpty();
        assertThat(queued()).isZero();

        Instant later = now.plus(2, ChronoUnit.HOURS);
        doReturn(later).when(clock).now();
        assertThat(sweep(later)).isEqualTo(1);
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c).containsEntry("type", "APPROVAL"));
        // la misma ventana no se vuelve a barrer
        assertThat(sweep(later.plusSeconds(60))).isZero();
    }

    @Test
    void endorsementTriggers() {
        String reading = link("Lectura");
        assertThat(configure(teacher, settings(true, false, null, 70, true))).hasStatusOk();
        complete(student, reading);
        process();
        assertThat(certificates(studentId)).isEmpty();

        endorse(studentId);
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c).containsEntry("status", "VALID"));
    }

    @Test
    void meetingJoinTriggers() {
        assertThat(configure(teacher, settings(true, false, 100, 70, false))).hasStatusOk();
        UUID event = UUID.randomUUID();
        UUID meeting = UUID.randomUUID();
        sql(j -> j.update("""
                INSERT INTO event (id, tenant_id, course_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by,
                                   meeting_id, meeting_held_at)
                VALUES (?, ?, ?::uuid, 'Clase', now() - interval '1 hour', 60, 'America/Guayaquil', 'ONLINE', 'https://example.org/sala', ?::uuid,
                        ?, now() - interval '1 hour')""", event, t.tenantId(), courseId, teacherId, meeting));
        assertThat(api.get(student, certificate() + "/me")).hasStatusOk().bodyJson().extractingPath("$.participation").isEqualTo("IN_PROGRESS");

        // MeetingService.join registra la entrada y publica el evento fuera de toda transacción
        sql(j -> j.update("INSERT INTO event_meeting_join (tenant_id, meeting_id, user_id, event_id) VALUES (?, ?, ?::uuid, ?)",
                t.tenantId(), meeting, studentId, event));
        TenantContext.runAs(t.tenantId(), () -> publisher.publishEvent(new MeetingJoined(event, UUID.fromString(courseId),
                UUID.fromString(studentId))));
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c).containsEntry("status", "VALID"));
    }

    /** Ruling 4: si encolar falla al entrar a una sesión, la entrada no se rompe (se registra y sigue). */
    @Test
    void failingMeetingJoinQueueDoesNotPropagate() {
        assertThat(configure(teacher, settings(true, false, 100, 70, false))).hasStatusOk();
        // una persona que no existe: la clave foránea de la cola falla
        assertThatCode(() -> TenantContext.runAs(t.tenantId(), () -> publisher.publishEvent(new MeetingJoined(UUID.randomUUID(),
                UUID.fromString(courseId), UUID.randomUUID())))).doesNotThrowAnyException();
        assertThat(queued()).isZero();
    }

    @Test
    void revokedIsNotReissued() {
        String reading = link("Lectura");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);
        process();
        String id = sql(j -> j.queryForObject("SELECT id::text FROM certificate WHERE user_id = ?::uuid", String.class, studentId));
        String code = (String) certificates(studentId).getFirst().get("code");
        assertThat(api.post(admin, "/api/tenant/certificates/" + id + "/revoke", "{\"reason\":\"Emitido por error\"}")).hasStatus(204);

        // un ítem obligatorio nuevo la saca de «Cumple»; completarlo es un acto suyo y vuelve a cumplir
        String annex = link("Anexo");
        complete(student, annex);
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(queued()).isZero();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c)
                .containsEntry("status", "REVOKED").containsEntry("code", code));
        // tampoco «Emitir a todos los que cumplen»
        assertThat(api.post(teacher, certificate() + "/orders", "{\"kind\":\"ISSUE_QUALIFIED\"}")).hasStatus(202);
        TenantContext.runAs(t.tenantId(), () -> jobs.processOrders(50));
        assertThat(allCertificates()).isEqualTo(1);
        assertThat(notices()).isEqualTo(1);
        // y la verificación pública del código viejo sigue diciendo «Revocado»
        assertThat(mvc.get().uri("/api/public/certificates/" + code).header("Host", t.host()).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("REVOKED");
    }

    int attempts() { return sql(j -> j.queryForObject("SELECT attempts FROM certificate_check", Integer.class)); }

    void at(Instant now) { doReturn(now).when(clock).now(); }

    void storeFails() { doThrow(new IllegalStateException("almacén caído")).when(assets).store(any(byte[].class), any(ImportRequest.class)); }

    /** Un fallo no se reintenta en la vuelta siguiente: la fila espera 30 s, luego 1 min, 2 min… (Ruling 14). */
    @Test
    void aFailedIssueWaitsBeforeRetrying() {
        String reading = link("Lectura");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);
        Instant t0 = Instant.now();
        at(t0);
        storeFails();

        process();
        assertThat(attempts()).isEqualTo(1);
        process();   // la vuelta siguiente, en el mismo instante: la fila espera
        at(t0.plusSeconds(29));
        process();
        assertThat(attempts()).isEqualTo(1);
        at(t0.plusSeconds(31));
        process();
        assertThat(attempts()).isEqualTo(2);
        at(t0.plusSeconds(31 + 59));   // ahora espera un minuto
        process();
        assertThat(attempts()).isEqualTo(2);
        at(t0.plusSeconds(31 + 61));
        process();
        assertThat(attempts()).isEqualTo(3);
        assertThat(queued()).isEqualTo(1);
        assertThat(allCertificates()).isZero();
    }

    /** Un corte del almacén de tres minutos no le cuesta el certificado a nadie: al volver, la fila pendiente se emite. */
    @Test
    void aThreeMinuteOutageIsSurvived() {
        String reading = link("Lectura");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);
        Instant t0 = Instant.now();
        storeFails();
        for (int second = 0; second < 180; second += 10) {   // el planificador da una vuelta cada 10 s durante el corte
            at(t0.plusSeconds(second));
            process();
        }
        assertThat(queued()).isEqualTo(1);
        assertThat(attempts()).isBetween(2, 4);

        doCallRealMethod().when(assets).store(any(byte[].class), any(ImportRequest.class));
        for (int second = 180; second <= 600 && queued() > 0; second += 10) {
            at(t0.plusSeconds(second));
            process();
        }
        assertThat(queued()).isZero();
        assertThat(certificates(studentId)).singleElement().satisfies(c -> assertThat(c).containsEntry("status", "VALID"));
    }

    /** Solo se abandona tras 24 h de fallos, con un ERROR que nombra institución, curso y persona; sin PDF ni aviso sueltos. */
    @Test
    void givesUpOnlyAfterTheRetryBudget() {
        String reading = link("Lectura");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);
        Instant t0 = Instant.now();
        storeFails();
        for (int hour = 0; hour <= 23; hour++) {   // la espera nunca pasa de una hora: cada vuelta encuentra la fila lista
            at(t0.plus(hour, ChronoUnit.HOURS).plusSeconds(hour));
            process();
        }
        assertThat(queued()).isEqualTo(1);
        assertThat(attempts()).isGreaterThanOrEqualTo(24);

        Logger logger = (Logger) LoggerFactory.getLogger(CertificateJobs.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            at(t0.plus(24, ChronoUnit.HOURS).plusSeconds(60));
            process();
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(queued()).isZero();
        assertThat(allCertificates()).isZero();
        assertThat(notices()).isZero();
        assertThat(this.<Long>sql(j -> j.queryForObject("SELECT count(*) FROM asset WHERE purpose = 'CERTIFICATE'", Long.class))).isZero();
        assertThat(appender.list).filteredOn(e -> e.getLevel() == Level.ERROR).singleElement()
                .satisfies(e -> assertThat(e.getFormattedMessage()).contains(t.tenantId().toString(), courseId, studentId));
    }

    /** Un acto nuevo renueva la fila pendiente: vuelve a tener todos sus intentos y se revisa ya, sin esperar. */
    @Test
    void aNewActRenewsAPendingCheck() {
        String reading = link("Lectura");
        String optional = link("Opcional");
        required(optional, false);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(student, reading);
        Instant t0 = Instant.now();
        at(t0);
        storeFails();
        process();
        at(t0.plusSeconds(31));
        process();
        assertThat(attempts()).isEqualTo(2);

        complete(student, optional);
        assertThat(attempts()).isZero();
        assertThat(this.<Boolean>sql(j -> j.queryForObject("SELECT retry_at IS NULL FROM certificate_check", Boolean.class))).isTrue();
        doCallRealMethod().when(assets).store(any(byte[].class), any(ImportRequest.class));
        process();
        assertThat(queued()).isZero();
        assertThat(allCertificates()).isEqualTo(1);
    }

    /**
     * Encolar dentro de la transacción de un acto va tras un punto de guardado: si falla (aquí, una persona inexistente), la transacción
     * del acto sigue utilizable y lo demás se confirma.
     */
    @Test
    void failingQueueInsideAnActDoesNotBreakIt() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        UUID course = UUID.fromString(courseId);
        TenantContext.runAs(t.tenantId(), () -> new TransactionTemplate(txm).executeWithoutResult(s -> {
            triggers.endorsed(course, List.of(UUID.randomUUID()));
            triggers.endorsed(course, List.of(UUID.fromString(studentId)));
        }));
        assertThat(this.<List<UUID>>sql(j -> j.queryForList("SELECT user_id FROM certificate_check", UUID.class)))
                .containsExactly(UUID.fromString(studentId));
    }

    /** Quien no es estudiante del curso («Profesor sin edición» que completa un ítem) se encola, pero el trabajo lo descarta sin emitir. */
    @Test
    void staffActsAreDroppedByTheJob() {
        String reading = link("Lectura");
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        complete(assistant, reading);
        assertThat(queued()).isEqualTo(1);
        process();
        assertThat(queued()).isZero();
        assertThat(allCertificates()).isZero();
    }
}
