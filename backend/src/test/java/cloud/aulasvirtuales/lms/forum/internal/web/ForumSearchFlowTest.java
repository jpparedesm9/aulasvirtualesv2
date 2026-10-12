package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.forum.internal.ForumProperties;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Búsqueda de texto completo del foro (spec §3, §6; reglas R3 y R8). */
class ForumSearchFlowTest extends ForumFlowSupport {

    @Autowired ForumProperties props;

    private MvcTestResult searchAt(String host, String token, String courseForum, Map<String, String> params) {
        var req = mvc.get().uri(courseForum + "/search").header("Host", host).header("Authorization", "Bearer " + token);
        params.forEach(req::param);
        return req.exchange();
    }

    private MvcTestResult search(String token, String q) { return search(token, q, null, null); }

    private MvcTestResult search(String token, String q, String cursor, Integer limit) {
        var req = mvc.get().uri(forum() + "/search").header("Host", t.host()).header("Authorization", "Bearer " + token);
        if (q != null) req.param("q", q);
        if (cursor != null) req.param("cursor", cursor);
        if (limit != null) req.param("limit", limit.toString());
        return req.exchange();
    }

    private List<String> postIds(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.items[*].postId");
    }

    private String post(String id) { return forum() + "/posts/" + id; }

    private String createTopicOk(String token, String title, String body) {
        var r = createTopic(token, "GENERAL", title, body, List.of());
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private static String cursor(String plain) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- idioma

    @Test
    void findsBySpanishStemmingAndAccents() {
        String topicId = createTopicOk(student, "Dudas", "Una pregunta sobre matematica basica");
        String root = rootPost(student, topicId);

        var r = search(student2, "matemáticas");
        assertThat(postIds(r)).containsExactly(root);
        assertThat(TenantApi.<String>json(r, "$.items[0].topicId")).isEqualTo(topicId);
        assertThat(TenantApi.<String>json(r, "$.items[0].topicTitle")).isEqualTo("Dudas");
        assertThat(TenantApi.<String>json(r, "$.items[0].category")).isEqualTo("GENERAL");
        assertThat(TenantApi.<String>json(r, "$.items[0].author.id")).isEqualTo(studentId.toString());
        assertThat(TenantApi.<String>json(r, "$.items[0].createdAt")).isNotBlank();
        assertThat(TenantApi.<String>json(r, "$.items[0].snippet")).contains("matematica");
        assertThat(TenantApi.<Object>json(r, "$.nextCursor")).isNull();

        assertThat(postIds(search(student2, "preguntas"))).containsExactly(root);       // plural
        assertThat(postIds(search(student2, "MATEMÁTICA"))).containsExactly(root);      // mayúsculas
        assertThat(postIds(search(student2, "geografia"))).isEmpty();
    }

    @Test
    void findsTitleAndBody() {
        String a = createTopicOk(student, "Integrales dobles", "Cuerpo sin la palabra");
        String rootA = rootPost(student, a);
        String b = createTopicOk(student, "Otro tema", "Nada que ver");
        String reply = replyOk(student2, b, rootPost(student, b), "Hablemos de integrales impropias");

        var r = search(teacher, "integral");
        assertThat(postIds(r)).containsExactlyInAnyOrder(rootA, reply);
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.postId=='" + reply + "')].topicTitle")).containsExactly("Otro tema");
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.postId=='" + reply + "')].topicId")).containsExactly(b);
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.postId=='" + rootA + "')].topicTitle"))
                .containsExactly("Integrales dobles");
    }

    // ---------------------------------------------------------------- visibilidad

    @Test
    void neverReturnsHiddenOrDeleted() {
        String topicId = createTopicOk(student, "Biologia", "Raiz del tema");
        String root = rootPost(student, topicId);
        String hidden = replyOk(student2, topicId, root, "fotosintesis ofensiva");
        String tomb = replyOk(student2, topicId, root, "fotosintesis borrada con respuestas");
        replyOk(student, topicId, tomb, "Respuesta al borrado");
        String gone = replyOk(student2, topicId, root, "fotosintesis borrada sin respuestas");
        String visible = replyOk(student2, topicId, root, "fotosintesis visible");
        assertThat(postIds(search(student, "fotosintesis"))).hasSize(4);

        assertThat(api.post(teacher, post(hidden) + "/hide", "{}")).hasStatusOk();
        assertThat(api.delete(student2, post(tomb))).hasStatus(204);
        assertThat(api.delete(student2, post(gone))).hasStatus(204);

        for (String token : List.of(student, student2, teacher, admin)) {             // también moderadores y la autora
            var r = search(token, "fotosintesis");
            assertThat(postIds(r)).containsExactly(visible);
            assertThat(TenantApi.body(r)).doesNotContain("ofensiva").doesNotContain("borrada");
        }
        assertThat(postIds(search(teacher, "mensaje eliminado"))).isEmpty();          // el relleno de la lápida no se busca
        assertThat(postIds(search(student2, "ofensiva"))).isEmpty();
    }

    @Test
    void hiddenRootTitleNotSearchableByStudents() {
        String topicId = createTopicOk(student, "Criptografia secreta", "Cuerpo de la raiz");
        String root = rootPost(student, topicId);
        String reply = replyOk(student2, topicId, root, "Comento sobre criptografia");
        assertThat(postIds(search(student2, "secreta"))).containsExactly(root);

        assertThat(api.post(teacher, post(root) + "/hide", "{}")).hasStatusOk();

        // quien no modera ni es autora de la raíz: ni el título se busca ni viaja con las respuestas
        assertThat(postIds(search(student2, "secreta"))).isEmpty();
        var asStudent2 = search(student2, "criptografia");
        assertThat(postIds(asStudent2)).containsExactly(reply);
        assertThat(TenantApi.<Object>json(asStudent2, "$.items[0].topicTitle")).isNull();
        assertThat(TenantApi.body(asStudent2)).doesNotContain("secreta").doesNotContain("Cuerpo de la raiz");
        assertThat(TenantApi.body(search(student2, "raiz"))).doesNotContain(root);

        // la moderadora y la autora de la raíz sí encuentran el título (sin el cuerpo oculto)
        for (String token : List.of(teacher, student)) {
            var r = search(token, "secreta");
            assertThat(TenantApi.<List<String>>json(r, "$.items[*].topicId")).containsExactly(topicId);
            assertThat(TenantApi.<String>json(r, "$.items[0].topicTitle")).isEqualTo("Criptografia secreta");
            assertThat(TenantApi.<Object>json(r, "$.items[0].postId")).isNull();
            assertThat(TenantApi.<Object>json(r, "$.items[0].snippet")).isNull();
            assertThat(TenantApi.body(r)).doesNotContain("Cuerpo de la raiz");
            var both = search(token, "criptografia");
            assertThat(TenantApi.<List<String>>json(both, "$.items[*].topicTitle"))
                    .containsExactly("Criptografia secreta", "Criptografia secreta");
            assertThat(postIds(search(token, "raiz"))).isEmpty();                     // el cuerpo oculto no se busca
        }

        assertThat(api.post(teacher, post(root) + "/unhide", "{}")).hasStatusOk();
        assertThat(postIds(search(student2, "secreta"))).containsExactly(root);
    }

    @Test
    void neverReturnsOtherCourseOrTenant() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        String otherForum = "/api/tenant/courses/" + other + "/forum";
        assertThat(api.post(student, otherForum + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"Astronomia\",\"body\":\"Astronomia en el curso 2\",\"attachmentIds\":[]}"))
                .hasStatus(201);

        TestFixtures.ProvisionedTenant foreign = fixtures.provision("foro-otra");
        TenantApi foreignApi = new TenantApi(mvc, foreign.host());
        String foreignAdmin = foreignApi.login(foreign.adminEmail(), foreign.adminPassword());
        String foreignCourse = TenantApi.json(foreignApi.post(foreignAdmin, "/api/tenant/courses",
                "{\"shortName\":\"X1\",\"fullName\":\"X\"}"), "$.id");
        String foreignForum = "/api/tenant/courses/" + foreignCourse + "/forum";
        assertThat(foreignApi.post(foreignAdmin, foreignForum + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"Astronomia ajena\",\"body\":\"Astronomia fuera\",\"attachmentIds\":[]}"))
                .hasStatus(201);

        String mine = createTopicOk(student, "Astronomia propia", "Astronomia aqui");

        var here = search(student, "astronomia");
        assertThat(TenantApi.<List<String>>json(here, "$.items[*].topicId")).containsExactly(mine);
        assertThat(TenantApi.<List<String>>json(searchAt(t.host(), student, otherForum, Map.of("q", "astronomia")), "$.items[*].topicTitle"))
                .containsExactly("Astronomia");
        assertThat(TenantApi.<List<String>>json(searchAt(foreign.host(), foreignAdmin, foreignForum, Map.of("q", "astronomia")),
                "$.items[*].topicTitle")).containsExactly("Astronomia ajena");
        // el curso de otra institución no existe aquí, ni este allí
        assertThat(searchAt(foreign.host(), foreignAdmin, forum(), Map.of("q", "astronomia"))).hasStatus(404);
    }

    @Test
    void outsiderGets404() {
        createTopicOk(student, "Privado", "Contenido privado");
        assertThat(search(outsider, "privado")).hasStatus(404);
        assertThat(search(outsider, "x")).hasStatus(404);                                // ni siquiera valida antes de autorizar
        assertThat(searchAt(t.host(), student, "/api/tenant/courses/" + UUID.randomUUID() + "/forum", Map.of("q", "privado")))
                .hasStatus(404);
    }

    // ---------------------------------------------------------------- entrada

    @Test
    void tooShortQueryIs422() {
        createTopicOk(student, "Tema", "ab cd");
        assertThat(search(student, null)).hasStatus(422);
        assertThat(search(student, "")).hasStatus(422);
        assertThat(search(student, "a")).hasStatus(422);
        assertThat(search(student, "   a   ")).hasStatus(422);
        assertThat(search(student, "x".repeat(101))).hasStatus(422);
        assertThat(search(student, "ab\u0000")).hasStatus(422);                           // controles: nunca un 500
        assertThat(search(student, " ab ")).hasStatusOk();
        assertThat(search(student, "x".repeat(100))).hasStatusOk();
    }

    @Test
    void operatorsInQueryAreHarmless() {
        String topicId = createTopicOk(student, "Laboratorio", "Reacciones de quimica organica");
        String root = rootPost(student, topicId);
        int before = countPosts();
        for (String q : List.of("a' OR 1=1 --", "& | !", "\"sin cerrado", "'; DROP TABLE forum_post; --",
                "!!", "<->", "\\\\", "%_%", "' OR ''='")) {
            var r = search(student, q);
            assertThat(r).as(q).hasStatusOk();
            assertThat(TenantApi.<List<String>>json(r, "$.items[*].postId")).as(q).isEmpty();
        }
        assertThat(postIds(search(student, "\"reacciones de quimica\""))).containsExactly(root);    // frase
        assertThat(postIds(search(student, "quimica -organica"))).isEmpty();                       // negación
        assertThat(postIds(search(student, "quimica or fisica"))).containsExactly(root);
        assertThat(countPosts()).isEqualTo(before);
    }

    private int countPosts() {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject("SELECT count(*) FROM forum_post", Integer.class));
        return out[0];
    }

    @Test
    void snippetIsPlainText() {
        // la API rechaza HTML crudo; se planta directamente (contenido heredado o que eludiera el validador): defensa en profundidad
        String root = rootPost(student, createTopicOk(student, "Formato", "Provisional"));
        tenantSql(j -> j.update("UPDATE forum_post SET body = ? WHERE id = ?::uuid",
                "Texto con <b>negrita</b> y <script>x</script> sobre geometria & cosas", root));
        var r = search(student2, "geometria");
        String snippet = TenantApi.json(r, "$.items[0].snippet");
        assertThat(snippet).contains("geometria").contains("negrita")
                .doesNotContain("<").doesNotContain(">").doesNotContain("&lt;").doesNotContain("&gt;");

        // acotado y sin partir un par sustituto
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 300; i++) body.append("😀geometria ");
        createTopicOk(student, "Largo", body.toString().strip());
        var longR = search(student2, "geometria");
        for (String s : TenantApi.<List<String>>json(longR, "$.items[*].snippet")) {
            assertThat(s.length()).isLessThanOrEqualTo(201);
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (Character.isHighSurrogate(c)) assertThat(i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))).isTrue();
                if (Character.isLowSurrogate(c)) assertThat(i > 0 && Character.isHighSurrogate(s.charAt(i - 1))).isTrue();
            }
        }
    }

    // ---------------------------------------------------------------- paginación

    @Test
    void paginatesStably() {
        String topicId = createTopicOk(student, "Algebra lineal", "algebra algebra algebra");
        String root = rootPost(student, topicId);
        for (int i = 0; i < 4; i++) replyOk(student2, topicId, root, "algebra igual");             // empates exactos de rango
        replyOk(student2, topicId, root, "algebra y algebra");
        replyOk(student2, topicId, root, "una mencion de algebra entre muchas otras palabras distintas");

        List<String> all = postIds(search(student, "algebra", null, 50));
        assertThat(all).hasSize(7).doesNotHaveDuplicates();
        assertThat(all.getFirst()).isEqualTo(root);                                             // título + cuerpo: mayor rango

        for (int size : new int[] {1, 2, 3}) {
            List<String> seen = new ArrayList<>();
            String cursor = null;
            for (int page = 0; page < 20; page++) {
                var r = search(student, "algebra", cursor, size);
                List<String> ids = postIds(r);
                assertThat(ids.size()).isLessThanOrEqualTo(size);
                seen.addAll(ids);
                cursor = TenantApi.json(r, "$.nextCursor");
                if (cursor == null) break;
            }
            assertThat(seen).as("limit " + size).containsExactlyElementsOf(all);
        }
    }

    @Test
    void badCursorIs422() {
        createTopicOk(student, "Tema", "logica");
        String id = UUID.randomUUID().toString();
        for (String c : List.of("nope", "%%%", cursor("S|zz|" + id), cursor("S|7fc00000|" + id), cursor("S|7f800000|" + id),
                cursor("S|bf800000|" + id), cursor("S|3f800000|no-uuid"), cursor("S|3f800000"), cursor("P|1|" + id),
                cursor("T||1|" + id))) {
            assertThat(search(student, "logica", c, null)).as(c).hasStatus(422);
        }
        String wallCursor = TenantApi.json(listTopics(student, "?limit=1"), "$.nextCursor");
        if (wallCursor != null) assertThat(search(student, "logica", wallCursor, null)).hasStatus(422);
        assertThat(search(student, "logica", cursor("S|3f800000|" + id), null)).hasStatusOk();
    }

    @Test
    void limitIsClamped() {
        String topicId = createTopicOk(student, "Estadistica", "estadistica");
        String root = rootPost(student, topicId);
        int extra = props.maxPageSize() + 5;
        tenantSql(j -> j.update("""
                INSERT INTO forum_post (id, tenant_id, topic_id, parent_id, depth, author_id, body)
                SELECT gen_random_uuid(), ?::uuid, ?::uuid, ?::uuid, 1, ?::uuid, 'estadistica ' || g FROM generate_series(1, ?) g""",
                t.tenantId().toString(), topicId, root, student2Id.toString(), extra));

        assertThat(postIds(search(student, "estadistica", null, null))).hasSize(props.defaultPageSize());
        assertThat(postIds(search(student, "estadistica", null, 0))).hasSize(1);
        assertThat(postIds(search(student, "estadistica", null, -7))).hasSize(1);
        var max = search(student, "estadistica", null, 100_000);
        assertThat(postIds(max)).hasSize(props.maxPageSize());
        assertThat(TenantApi.<String>json(max, "$.nextCursor")).isNotNull();
        assertThat(new HashSet<>(postIds(max))).hasSize(props.maxPageSize());
    }
}
