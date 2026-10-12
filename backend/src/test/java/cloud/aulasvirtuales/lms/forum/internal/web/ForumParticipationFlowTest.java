package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Informe de participación y CSV (Task 10): todos los estudiantes con matrícula vigente (también con participación cero), conteos
 * vivos, tardíos en el límite exacto, paginación estable con empates, acceso solo del docente, y un CSV sin inyección de fórmulas,
 * sin correos, con BOM, sin caché y con nombre de archivo saneado.
 */
class ForumParticipationFlowTest extends ForumFlowSupport {

    private static final Instant DUE = Instant.parse("2026-03-01T12:00:00Z");

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    private String report(String spaceId) { return forum() + "/activities/" + spaceId + "/participation"; }

    /** Actividad OPEN publicada con el título dado; devuelve el id de su espacio. */
    private String activityTitled(String title, boolean acceptAnswers) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sec " + title.hashCode() + "\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"%s\",\"prompt\":\"Consigna\",\"policy\":\"OPEN\",\"acceptAnswers\":%s}"
                        .formatted(sectionId, title.replace("\"", "\\\""), acceptAnswers));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    private String topicIn(String token, String sp, String title) {
        var r = api.post(token, space(sp) + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"%s\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private String rootOf(String sp, String topic) { return TenantApi.json(api.get(teacher, space(sp) + "/topics/" + topic), "$.posts[0].id"); }

    private String replyIn(String token, String sp, String topic, String body) {
        var r = api.post(token, space(sp) + "/topics/" + topic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"%s\",\"attachmentIds\":[]}".formatted(rootOf(sp, topic), body));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private MvcTestResult page(String token, String sp, String query) { return api.get(token, report(sp) + query); }

    private List<String> usernames(String token, String sp) { return TenantApi.json(page(token, sp, "?limit=50"), "$.items[*].username"); }

    private Object field(String sp, String username, String field) {
        List<Object> v = TenantApi.json(page(teacher, sp, "?limit=50"), "$.items[?(@.username=='" + username + "')]." + field);
        return v.isEmpty() ? null : v.get(0);
    }

    private void setCreatedAt(String postId, Instant at) {
        tenantSql(j -> j.update("UPDATE forum_post SET created_at = ?::timestamptz WHERE id = ?::uuid", at.toString(), postId));
    }

    private void setDisplayName(UUID userId, String name) {
        tenantSql(j -> j.update("UPDATE app_user SET display_name = ? WHERE id = ?", name, userId));
    }

    private MvcTestResult csv(String token, String sp) { return api.get(token, report(sp) + ".csv"); }

    private static String text(MvcTestResult r) {
        try {
            return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void reportListsStudentsWithZeroParticipation() {
        String sp = activitySpace("Debate").toString();
        var r = page(teacher, sp, "");
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(usernames(teacher, sp)).containsExactlyInAnyOrder("alumna", "alumno2");        // la docente y la visita no son estudiantes
        assertThat(field(sp, "alumna", "topics")).isEqualTo(0);
        assertThat(field(sp, "alumna", "replies")).isEqualTo(0);
        assertThat(field(sp, "alumna", "late")).isEqualTo(0);
        assertThat(field(sp, "alumna", "acceptedAnswers")).isEqualTo(0);
        assertThat(field(sp, "alumna", "firstAt")).isNull();
        assertThat(field(sp, "alumna", "lastAt")).isNull();
        assertThat(field(sp, "alumna", "name")).isEqualTo("Usuario alumna");
        assertThat(TenantApi.<Object>json(r, "$.nextCursor")).isNull();
    }

    @Test
    void countsTopicsRepliesAndLate() {
        String sp = activityTitled("Plazo", true);
        tenantSql(j -> j.update("UPDATE forum_activity SET due_at = ?::timestamptz WHERE space_id = ?::uuid", DUE.toString(), sp));
        String topic = topicIn(student, sp, "Mi tema");
        String onTime = replyIn(student, sp, topic, "En el límite exacto");
        String late = replyIn(student, sp, topic, "Un microsegundo tarde");
        String theirs = replyIn(student2, sp, topic, "De la otra");
        setCreatedAt(rootOf(sp, topic), DUE.minus(1, ChronoUnit.HOURS));
        setCreatedAt(onTime, DUE);                                                    // created_at == due_at: NO es tarde
        setCreatedAt(late, DUE.plus(1, ChronoUnit.MICROS));                          // un microsegundo después: tarde
        setCreatedAt(theirs, DUE.plus(2, ChronoUnit.DAYS));

        assertThat(field(sp, "alumna", "topics")).isEqualTo(1);
        assertThat(field(sp, "alumna", "replies")).isEqualTo(2);
        assertThat(field(sp, "alumna", "late")).isEqualTo(1);
        assertThat(Instant.parse((String) field(sp, "alumna", "firstAt"))).isEqualTo(DUE.minus(1, ChronoUnit.HOURS));
        assertThat(Instant.parse((String) field(sp, "alumna", "lastAt"))).isEqualTo(DUE.plus(1, ChronoUnit.MICROS));
        assertThat(field(sp, "alumno2", "topics")).isEqualTo(0);
        assertThat(field(sp, "alumno2", "replies")).isEqualTo(1);
        assertThat(field(sp, "alumno2", "late")).isEqualTo(1);

        // el SQL del informe y ActivityDeadlines.isLate (el «tarde» de cada mensaje en la vista) coinciden, también en el límite
        assertThat(TenantApi.<List<Boolean>>json(api.get(teacher, space(sp) + "/topics/" + topic),
                "$.posts[?(@.id=='" + onTime + "')].late")).containsExactly(false);
        assertThat(TenantApi.<List<Boolean>>json(api.get(teacher, space(sp) + "/topics/" + topic),
                "$.posts[?(@.id=='" + late + "')].late")).containsExactly(true);

        // aceptadas: cuenta la del estudiante; oculta o eliminada no cuenta; un accepted_at rancio en un eliminado tampoco
        assertThat(api.put(teacher, space(sp) + "/topics/" + topic + "/accepted", "{\"postId\":\"%s\"}".formatted(onTime))).hasStatusOk();
        assertThat(field(sp, "alumna", "acceptedAnswers")).isEqualTo(1);
        assertThat(api.post(teacher, space(sp) + "/posts/" + onTime + "/hide", "{}")).hasStatusOk();
        assertThat(field(sp, "alumna", "acceptedAnswers")).isEqualTo(0);
        assertThat(field(sp, "alumna", "replies")).isEqualTo(2);                       // ocultar no es borrar: sigue contando

        assertThat(api.delete(student, space(sp) + "/posts/" + late)).hasStatus(204);
        tenantSql(j -> j.update("UPDATE forum_post SET accepted_at = now() WHERE id = ?::uuid", late));   // carrera accept/delete
        assertThat(field(sp, "alumna", "replies")).isEqualTo(1);
        assertThat(field(sp, "alumna", "late")).isEqualTo(0);                          // el eliminado no cuenta como tardío
        assertThat(field(sp, "alumna", "acceptedAnswers")).isEqualTo(0);
    }

    @Test
    void suspendedOrExpiredEnrolmentNotListed() {
        String sp = activitySpace("Matrículas").toString();
        List<String> enrolments = TenantApi.json(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?size=50"),
                "$.content[?(@.user.username=='alumna')].enrollmentId");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrolments.get(0), "{\"suspended\":true}"))
                .hasStatusOk();
        assertThat(usernames(teacher, sp)).containsExactly("alumno2");

        List<String> other = TenantApi.json(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?size=50"),
                "$.content[?(@.user.username=='alumno2')].enrollmentId");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + other.get(0),
                "{\"startsAt\":\"2020-01-01T00:00:00Z\",\"endsAt\":\"2020-02-01T00:00:00Z\"}")).hasStatusOk();
        assertThat(usernames(teacher, sp)).isEmpty();
    }

    @Test
    void studentCannotSeeReport() {
        String sp = activitySpace("Privado").toString();
        assertThat(page(student, sp, "")).hasStatus(403);
        assertThat(csv(student, sp)).hasStatus(403);
        assertThat(page(outsider, sp, "")).hasStatus(404);
        assertThat(csv(outsider, sp)).hasStatus(404);
        assertThat(page(admin, sp, "")).hasStatusOk();
    }

    @Test
    void reportOfOtherCourseIs404() {
        String sp = activitySpace("De este curso").toString();
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        String path = "/api/tenant/courses/" + otherCourse + "/forum/activities/" + sp + "/participation";
        assertThat(api.get(admin, path)).hasStatus(404);
        assertThat(api.get(admin, path + ".csv")).hasStatus(404);
        // el muro del curso no es una actividad
        UUID wall = UUID.fromString(TenantApi.json(api.get(teacher, forum() + "/space"), "$.spaceId"));
        assertThat(page(teacher, wall.toString(), "")).hasStatus(404);
        assertThat(page(teacher, UUID.randomUUID().toString(), "")).hasStatus(404);
    }

    @Test
    void paginatesStablyWithTies() {
        String sp = activitySpace("Paginada").toString();
        List<UUID> all = new ArrayList<>(List.of(studentId, student2Id));
        for (int i = 0; i < 5; i++) {
            UUID u = UUID.fromString(api.createUser(admin, "extra" + i));
            enrol(u, "student");
            all.add(u);
        }
        // empates: cuatro con el mismo nombre; «Ángel» (con tilde) debe ir antes que «Beto» por el nombre normalizado
        setDisplayName(studentId, "Mismo Nombre");
        setDisplayName(student2Id, "mismo  nombre");
        setDisplayName(all.get(2), "MISMO NOMBRE");
        setDisplayName(all.get(3), "Mismo Nombre");
        setDisplayName(all.get(4), "Beto");
        setDisplayName(all.get(5), "Ángel");
        setDisplayName(all.get(6), "Zeta");

        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var r = page(teacher, sp, "?limit=2" + (cursor == null ? "" : "&cursor=" + cursor));
            assertThat(r).hasStatusOk();
            seen.addAll(TenantApi.<List<String>>json(r, "$.items[*].userId"));
            cursor = TenantApi.json(r, "$.nextCursor");
            pages++;
        } while (cursor != null && pages < 10);
        assertThat(pages).isEqualTo(4);
        assertThat(seen).hasSize(7).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(all.stream().map(UUID::toString).toList());
        assertThat(seen.get(0)).isEqualTo(all.get(5).toString());                        // Ángel
        assertThat(seen.get(1)).isEqualTo(all.get(4).toString());                        // Beto
        assertThat(seen.subList(2, 6)).isSorted();                                       // empate: por id
        assertThat(seen.get(6)).isEqualTo(all.get(6).toString());                        // Zeta

        // el límite se acota y un cursor manipulado es 422
        assertThat(TenantApi.<List<Object>>json(page(teacher, sp, "?limit=1000"), "$.items")).hasSize(7);
        assertThat(TenantApi.<List<Object>>json(page(teacher, sp, "?limit=0"), "$.items")).hasSize(1);
        assertThat(page(teacher, sp, "?cursor=basura")).hasStatus(422);
    }

    @Test
    void deletedUserShownAsDeleted() {
        String sp = activitySpace("Borrado").toString();
        String topic = topicIn(student2, sp, "Tema de quien se va");
        replyIn(student2, sp, topic, "Respuesta");
        replyIn(student, sp, topic, "Otra");
        tenantSql(j -> j.update("DELETE FROM app_user WHERE id = ?", student2Id));     // autor nulo en sus mensajes
        var r = page(teacher, sp, "");
        assertThat(r).hasStatusOk();
        assertThat(usernames(teacher, sp)).containsExactly("alumna");
        assertThat(field(sp, "alumna", "replies")).isEqualTo(1);
        assertThat(csv(teacher, sp)).hasStatusOk();
    }

    @Test
    void csvHasBomAndNoStoreAndSafeFilename() {
        String sp = activityTitled("Débate: ñandú \"ok\"/../x", false);
        var r = csv(teacher, sp);
        assertThat(r).hasStatusOk();
        var response = r.getResponse();
        byte[] bytes = response.getContentAsByteArray();
        assertThat(bytes[0]).isEqualTo((byte) 0xEF);
        assertThat(bytes[1]).isEqualTo((byte) 0xBB);
        assertThat(bytes[2]).isEqualTo((byte) 0xBF);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getContentType()).startsWith("text/csv");
        assertThat(response.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"participacion-debate-nandu-ok-x.csv\"");
        String[] lines = text(r).substring(1).split("\r\n");
        assertThat(lines[0]).isEqualTo("Nombre,Usuario,Temas,Respuestas,Primera participación,Última participación,Mensajes tardíos,Respuestas aceptadas");
        assertThat(lines).hasSize(3);
        assertThat(lines[1]).isEqualTo("Usuario alumna,alumna,0,0,,,0,0");

        tenantSql(j -> j.update("UPDATE app_user SET locale = 'en' WHERE id = ?", teacherId));
        var en = csv(api.login("profe", "ClaveUser123"), sp);
        assertThat(text(en).substring(1).split("\r\n")[0]).isEqualTo("Name,Username,Topics,Replies,First participation,Last participation,Late posts,Accepted answers");
    }

    @Test
    void csvEscapesFormulaInjection() {
        String sp = activitySpace("Inyección").toString();
        UUID[] extra = new UUID[3];
        for (int i = 0; i < 3; i++) {
            extra[i] = UUID.fromString(api.createUser(admin, "inj" + i));
            enrol(extra[i], "student");
        }
        setDisplayName(studentId, "=cmd|' /C calc'!A0");
        setDisplayName(student2Id, "+1");
        setDisplayName(extra[0], "-2");
        setDisplayName(extra[1], "@x");
        setDisplayName(extra[2], "\t=1");
        String body = text(csv(teacher, sp));
        for (String cell : List.of("'=cmd|' /C calc'!A0", "'+1", "'-2", "'@x", "'\t=1")) {
            assertThat(body).contains("\r\n" + cell + ",");
        }
        assertThat(body).doesNotContain("\r\n=").doesNotContain("\r\n+").doesNotContain("\r\n-").doesNotContain("\r\n@").doesNotContain("\r\n\t");
    }

    @Test
    void csvQuotesCommasQuotesAndNewlines() {
        String sp = activitySpace("Comillas").toString();
        setDisplayName(studentId, "Pérez, \"Ana\"\nMaría");
        String body = text(csv(teacher, sp));
        assertThat(body).contains("\"Pérez, \"\"Ana\"\"\nMaría\",alumna,");
    }

    @Test
    void csvDoesNotContainEmails() {
        String sp = activitySpace("Sin correos").toString();
        List<String> emails = new ArrayList<>();
        tenantSql(j -> emails.addAll(j.queryForList("SELECT email FROM app_user", String.class)));
        assertThat(emails).isNotEmpty();
        String csvBody = text(csv(teacher, sp));
        String jsonBody = TenantApi.body(page(teacher, sp, ""));
        for (String email : emails) {
            assertThat(csvBody).doesNotContain(email);
            assertThat(jsonBody).doesNotContain(email);
        }
        assertThat(jsonBody).doesNotContain("email");
    }

    @Test
    void csvOver20000RowsRejectedWithStructuredCode() {
        String sp = activitySpace("Enorme").toString();
        tenantSql(j -> {
            j.update("""
                    INSERT INTO app_user (id, tenant_id, username, email, status, display_name)
                    SELECT gen_random_uuid(), ?::uuid, 'bulk' || g, 'bulk' || g || '@x.test', 'ACTIVE', 'Bulk ' || g
                      FROM generate_series(1, 20001) g""", t.tenantId().toString());
            j.update("""
                    INSERT INTO enrollment (id, tenant_id, method_id, course_id, user_id, role_code, status, effective)
                    SELECT gen_random_uuid(), e.tenant_id, e.method_id, e.course_id, u.id, 'student', 'ACTIVE', true
                      FROM app_user u, (SELECT * FROM enrollment WHERE user_id = ?::uuid LIMIT 1) e
                     WHERE u.username LIKE 'bulk%'""", studentId.toString());
        });
        var r = csv(teacher, sp);
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("FORUM_REPORT_TOO_LARGE");
        assertThat(page(teacher, sp, "?limit=50")).hasStatusOk();                       // el informe en pantalla sigue paginando
    }
}
