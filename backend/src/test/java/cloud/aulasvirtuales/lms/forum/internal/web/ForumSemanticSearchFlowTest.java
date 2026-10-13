package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiStatus;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.forum.internal.SemanticIndexing;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Búsqueda por significado del foro (spec §6, Task 3): endpoints reales, indexado ejecutando el job en la prueba y un proveedor de
 * embeddings falso y determinista: cada texto es un vector de {@link #CONCEPTS} (1 si contiene la palabra) más un sesgo fijo en la
 * última dimensión, así el parecido de coseno con una consulta de una palabra es alto si y solo si el mensaje la contiene, igual
 * que la búsqueda por palabras: las pruebas de paridad comparan ambas sobre los mismos datos. Resultados y candidatos acotados
 * para probar los topes sin sembrar miles de mensajes.
 */
@TestPropertySource(properties = {"app.forum.semantic.limit=4", "app.forum.semantic.max-candidates=12",
        "app.forum.semantic.tick=PT0.001S"})
class ForumSemanticSearchFlowTest extends ForumFlowSupport {

    static final List<String> CONCEPTS = List.of("fotosintesis", "planta", "algebra", "matriz", "historia", "guerra", "musica");

    @MockitoBean AiGateway ai;
    @Autowired ApplicationContext context;

    volatile String model;
    volatile int dims;
    /** Textos de cada llamada a {@code embed} (también las del indexado; se vacía antes de lo que se mide). */
    final List<List<String>> calls = new CopyOnWriteArrayList<>();
    /** ¿Había transacción activa en cada llamada? */
    final List<Boolean> inTx = new CopyOnWriteArrayList<>();

    @BeforeEach
    void fakeProvider() {
        model = "modelo-a";
        dims = 8;
        when(ai.status()).thenReturn(new AiStatus(false, false, true));
        when(ai.embed(any())).thenAnswer(inv -> fake(inv.getArgument(0)));
    }

    EmbeddingResponse fake(EmbeddingRequest req) {
        boolean active = TransactionSynchronizationManager.isActualTransactionActive();
        inTx.add(active);
        calls.add(req.texts());
        if (active) throw new IllegalStateException("embed dentro de una transacción");   // como el gateway real
        List<float[]> out = new ArrayList<>();
        for (String text : req.texts()) out.add(vector(text, dims));
        return new EmbeddingResponse(out, model, dims, 0);
    }

    static float[] vector(String text, int d) {
        String lower = text.toLowerCase(Locale.ROOT);
        float[] v = new float[d];
        for (int i = 0; i < Math.min(CONCEPTS.size(), d - 1); i++) v[i] = lower.contains(CONCEPTS.get(i)) ? 1f : 0f;
        v[d - 1] = 0.1f;
        return v;
    }

    // ---------------------------------------------------------------- utilidades

    private void index() { SemanticIndexing.tick(context, t.tenantId()); }

    private String space(Object spaceId) { return forum() + "/spaces/" + spaceId; }

    private MvcTestResult semanticAt(String host, String token, String base, String q) {
        var req = mvc.get().uri(base + "/search/semantic").header("Host", host).header("Authorization", "Bearer " + token);
        if (q != null) req.param("q", q);
        return req.exchange();
    }

    private MvcTestResult semantic(String token, String base, String q) { return semanticAt(t.host(), token, base, q); }

    private MvcTestResult semantic(String token, String q) { return semantic(token, forum(), q); }

    private List<String> postIds(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo("OK");
        List<String> ids = TenantApi.json(r, "$.items[*].postId");
        assertThat(ids).as("la búsqueda por significado no devuelve aciertos solo de título").doesNotContainNull();
        return ids;
    }

    /** Ids de mensaje de la búsqueda por palabras (sin los aciertos de título oculto, que la semántica no tiene). */
    private List<String> lexical(String token, String base, String q) {
        var r = mvc.get().uri(base + "/search").header("Host", t.host()).header("Authorization", "Bearer " + token)
                .param("q", q).param("limit", "50").exchange();
        assertThat(r).hasStatusOk();
        return TenantApi.<List<String>>json(r, "$.items[*].postId").stream().filter(Objects::nonNull).toList();
    }

    /** Mismo conjunto de mensajes en las dos búsquedas para quien pregunta. */
    private List<String> parity(String token, String base, String q) {
        List<String> semantic = postIds(semantic(token, base, q));
        assertThat(semantic).as("paridad con la búsqueda por palabras").containsExactlyInAnyOrderElementsOf(lexical(token, base, q));
        return semantic;
    }

    private void assertStatus(MvcTestResult r, String status) {
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo(status);
        assertThat(TenantApi.<List<Object>>json(r, "$.items")).isEmpty();
    }

    private String createTopicOk(String token, String base, String title, String body) {
        var r = api.post(token, base + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"%s\",\"body\":\"%s\",\"attachmentIds\":[]}".formatted(title, body));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private String createTopicOk(String token, String title, String body) { return createTopicOk(token, forum(), title, body); }

    private String rootOf(String token, String base, String topicId) {
        return TenantApi.json(api.get(token, base + "/topics/" + topicId), "$.posts[0].id");
    }

    private String replyIn(String token, String base, String topicId, String parentId, String body) {
        var r = api.post(token, base + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"%s\",\"attachmentIds\":[]}".formatted(parentId, body));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String post(String id) { return forum() + "/posts/" + id; }

    /** Actividad publicada con la política dada (como en {@code ForumRespondFirstFlowTest}); devuelve el id de su espacio. */
    private String activityWith(String policy, String prompt) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sec " + policy + "\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Act %s\",\"prompt\":\"%s\",\"policy\":\"%s\",\"acceptAnswers\":false}"
                        .formatted(sectionId, policy, prompt, policy));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    // ---------------------------------------------------------------- resultados

    @Test
    void returnsTheMostSimilarFirst() {
        String a = createTopicOk(student, "Tema uno", "Hablemos de fotosintesis");
        String rootA = rootOf(student, forum(), a);
        String b = createTopicOk(student2, "Tema dos", "La fotosintesis en una planta");
        String rootB = rootOf(student, forum(), b);
        replyIn(student, forum(), b, rootB, "Una planta y algebra");                    // sin la palabra: parecido ~0.01
        String c = createTopicOk(student, "Tema tres", "Fotosintesis, planta y algebra");
        String rootC = rootOf(student, forum(), c);
        index();

        var r = semantic(student2, "fotosintesis");
        assertThat(postIds(r)).containsExactly(rootA, rootB, rootC);
        assertThat(TenantApi.<String>json(r, "$.items[0].topicId")).isEqualTo(a);
        assertThat(TenantApi.<String>json(r, "$.items[0].topicTitle")).isEqualTo("Tema uno");
        assertThat(TenantApi.<String>json(r, "$.items[0].snippet")).isEqualTo("Hablemos de fotosintesis");
        assertThat(TenantApi.<String>json(r, "$.items[0].category")).isEqualTo("GENERAL");
        assertThat(TenantApi.<String>json(r, "$.items[0].author.id")).isEqualTo(studentId.toString());
        assertThat(TenantApi.<String>json(r, "$.items[0].createdAt")).isNotBlank();
        assertThat(TenantApi.<Double>json(r, "$.items[0].score")).isEqualTo(1.0);
        assertThat(TenantApi.body(r)).as("sin cursor").doesNotContain("nextCursor");
        assertThat(postIds(semantic(student2, "musica"))).isEmpty();                  // nada parecido: OK con lista vacía
    }

    @Test
    void appliesMinSimilarityAndLimit() {
        String topic = createTopicOk(student, "Tema", "Raiz neutra");
        String root = rootOf(student, forum(), topic);
        List<String> replies = new ArrayList<>();
        for (int i = 0; i < 6; i++) replies.add(replyIn(student2, forum(), topic, root, "fotosintesis numero " + i));
        String weak = replyIn(student2, forum(), topic, root, "planta sin la palabra");
        index();

        List<String> ids = postIds(semantic(student, "fotosintesis"));
        assertThat(ids).hasSize(4).doesNotContain(weak, root).isSubsetOf(replies);   // limit = 4; min-similarity 0.30
        assertThat(postIds(semantic(student, "planta"))).containsExactly(weak);
    }

    @Test
    void appliesTheCandidateCapAfterVisibility() {
        String topic = createTopicOk(student, "Tema", "musica antigua");               // el más antiguo
        String root = rootOf(student, forum(), topic);
        List<String> newer = new ArrayList<>();
        for (int i = 0; i < 12; i++) newer.add(replyIn(student2, forum(), topic, root, "fotosintesis " + i));
        index();

        // max-candidates = 12: solo los 12 mensajes más recientes se comparan
        assertThat(postIds(semantic(student, "musica"))).isEmpty();
        // un oculto no ocupa plaza de candidato: la raíz entra
        assertThat(api.post(teacher, post(newer.get(5)) + "/hide", "{}")).hasStatusOk();
        assertThat(postIds(semantic(student, "musica"))).containsExactly(root);
    }

    @Test
    void scoreIsRoundedAndDescending() {
        String a = createTopicOk(student, "Uno", "fotosintesis y planta");
        createTopicOk(student, "Dos", "fotosintesis");
        createTopicOk(student, "Tres", "fotosintesis, planta, algebra");
        index();

        var r = semantic(student2, "fotosintesis");
        List<Double> scores = TenantApi.json(r, "$.items[*].score");
        assertThat(scores).hasSize(3).isSortedAccordingTo((x, y) -> Double.compare(y, x));
        for (double s : scores) assertThat(Math.abs(s * 1000 - Math.rint(s * 1000))).as("3 decimales: " + s).isLessThan(1e-6);
        // (1 + 0.01) / (sqrt(1.01) * sqrt(2.01)) = 0.70886…
        assertThat(TenantApi.<List<Double>>json(r, "$.items[?(@.topicId=='" + a + "')].score")).containsExactly(0.709);
        assertThat(scores).containsExactly(1.0, 0.709, 0.579);
    }

    @Test
    void tiesAreBrokenByIdInCandidatesAndResults() {
        String topic = createTopicOk(student, "Tema", "Raiz neutra");
        String root = rootOf(student, forum(), topic);
        for (int i = 0; i < 13; i++) replyIn(student2, forum(), topic, root, "respuesta " + i);
        // mismo instante para las 13 respuestas (más recientes que la raíz); la de menor id (orden de Postgres) habla de música
        tenantSql(j -> {
            j.update("UPDATE forum_post SET created_at = now() + interval '1 hour', body = 'fotosintesis igual' "
                    + "WHERE topic_id = ?::uuid AND depth = 1", topic);
            j.update("UPDATE forum_post SET body = 'musica distinta' WHERE id = (SELECT min(id::text)::uuid FROM forum_post "
                    + "WHERE topic_id = ?::uuid AND depth = 1)", topic);
        });
        List<String> expected = new ArrayList<>();
        tenantSql(j -> expected.addAll(j.queryForList("SELECT id::text FROM forum_post WHERE topic_id = ?::uuid AND depth = 1 "
                + "ORDER BY id DESC LIMIT 4", String.class, topic)));
        index();

        for (int run = 0; run < 3; run++) {
            // max-candidates = 12 de 13 empatadas en created_at: queda fuera la de menor id
            assertThat(postIds(semantic(student, "musica"))).isEmpty();
            // parecidos idénticos: id descendente
            var r = semantic(student, "fotosintesis");
            assertThat(postIds(r)).containsExactlyElementsOf(expected);
            assertThat(TenantApi.<List<Double>>json(r, "$.items[*].score")).containsOnly(1.0);
        }
    }

    @Test
    void snippetIsPlainText() {
        // la API rechaza HTML crudo; se planta directamente (contenido heredado o que eludiera el validador): defensa en profundidad
        String root = rootOf(student, forum(), createTopicOk(student, "Formato", "Provisional"));
        tenantSql(j -> j.update("UPDATE forum_post SET body = ? WHERE id = ?::uuid",
                "Texto con <b>negrita</b> y <script>x</script> sobre fotosintesis & cosas <img src=x onerror=y", root));
        index();
        var r = semantic(student2, "fotosintesis");
        assertThat(postIds(r)).containsExactly(root);
        String snippet = TenantApi.json(r, "$.items[0].snippet");
        assertThat(snippet).contains("fotosintesis").contains("negrita")
                .doesNotContain("<").doesNotContain(">").doesNotContain("&lt;").doesNotContain("&gt;").doesNotContain("onerror");
    }

    @Test
    void perUserQuotaStopsCallingTheProvider() {
        createTopicOk(student, "Tema", "fotosintesis");
        index();
        assertThat(semantic(student, "a")).hasStatus(422);                              // lo rechazado antes no gasta cupo
        doReturn(new AiStatus(true, true, false)).when(ai).status();
        assertStatus(semantic(student, "fotosintesis"), "UNAVAILABLE");                 // IA apagada: tampoco
        doReturn(new AiStatus(false, false, true)).when(ai).status();
        calls.clear();

        for (int i = 0; i < 20; i++) assertThat(postIds(semantic(student, "fotosintesis"))).as("búsqueda " + (i + 1)).hasSize(1);
        assertThat(calls).hasSize(20);
        calls.clear();
        assertStatus(semantic(student, "fotosintesis"), "UNAVAILABLE");                 // la 21.ª del minuto
        assertThat(calls).as("sin llamada al proveedor pasado el cupo").isEmpty();

        assertThat(postIds(semantic(student2, "fotosintesis"))).hasSize(1);             // otra persona: su propio cupo
        assertThat(calls).hasSize(1);
    }

    // ---------------------------------------------------------------- estados

    @Test
    void notReadyWhenSpaceHasNoVectors() {
        String root = rootOf(student, forum(), createTopicOk(student, "Tema", "fotosintesis"));
        assertStatus(semantic(student, "fotosintesis"), "NOT_READY");
        index();
        assertThat(postIds(semantic(student, "fotosintesis"))).containsExactly(root);
    }

    @Test
    void unavailableWhenEmbeddingStatusIsOff() {
        createTopicOk(student, "Tema", "fotosintesis");
        index();
        calls.clear();
        doReturn(new AiStatus(true, true, false)).when(ai).status();
        assertStatus(semantic(student, "fotosintesis"), "UNAVAILABLE");
        assertThat(calls).as("sin IA de embeddings no se llama al proveedor").isEmpty();

        doThrow(new IllegalStateException("estado roto")).when(ai).status();
        assertStatus(semantic(student, "fotosintesis"), "UNAVAILABLE");
        assertThat(calls).isEmpty();
    }

    @Test
    void unavailableForEachGatewayFailure() {
        createTopicOk(student, "Tema", "fotosintesis");
        index();
        for (RuntimeException e : List.of(new DomainException(ErrorCode.AI_NOT_CONFIGURED), new DomainException(ErrorCode.AI_BUSY),
                new DomainException(ErrorCode.AI_PROVIDER_ERROR), new RuntimeException("caída"), new IllegalStateException("tx"))) {
            doThrow(e).when(ai).embed(any());
            var r = semantic(student, "fotosintesis");
            assertThat(r).as(e.toString()).hasStatusOk();
            assertStatus(r, "UNAVAILABLE");
        }
        // respuestas inservibles del proveedor: tampoco un 5xx
        for (EmbeddingResponse bad : List.of(new EmbeddingResponse(List.of(), "modelo-a", 8, 0),
                new EmbeddingResponse(List.of(new float[8]), "modelo-a", 8, 0),                       // norma cero
                new EmbeddingResponse(List.of(new float[] {1, 0, 0}), "modelo-a", 8, 0),               // dimensiones
                new EmbeddingResponse(List.of(vector("fotosintesis", 8)), " ", 8, 0),
                new EmbeddingResponse(List.of(new float[] {Float.NaN, 1, 0, 0, 0, 0, 0, 0}), "modelo-a", 8, 0))) {
            doReturn(bad).when(ai).embed(any());
            assertStatus(semantic(student, "fotosintesis"), "UNAVAILABLE");
        }
        doReturn(null).when(ai).embed(any());
        assertStatus(semantic(student, "fotosintesis"), "UNAVAILABLE");
    }

    @Test
    void embedIsCalledOnceAndOutsideATransaction() {
        createTopicOk(student, "Tema", "fotosintesis");
        index();
        calls.clear();
        inTx.clear();

        assertThat(postIds(semantic(student, "  fotosintesis  "))).hasSize(1);
        assertThat(calls).containsExactly(List.of("fotosintesis"));                    // una llamada, con la consulta recortada
        assertThat(inTx).containsExactly(false);

        calls.clear();
        assertThat(semantic(student, "a")).hasStatus(422);                              // validación: sin llamar
        assertThat(semantic(outsider, "fotosintesis")).hasStatus(404);                  // autorización: sin llamar
        assertThat(calls).isEmpty();
    }

    // ---------------------------------------------------------------- modelo y dimensiones

    @Test
    void onlyCurrentModelVectorsAreUsed() {
        String a = rootOf(student, forum(), createTopicOk(student, "Uno", "fotosintesis"));
        String b = rootOf(student, forum(), createTopicOk(student, "Dos", "fotosintesis"));
        index();
        assertThat(postIds(semantic(student, "fotosintesis"))).containsExactlyInAnyOrder(a, b);

        tenantSql(j -> j.update("UPDATE forum_post_embedding SET model_id = 'modelo-viejo' WHERE post_id = ?::uuid", a));
        assertThat(postIds(semantic(student, "fotosintesis"))).containsExactly(b);

        model = "modelo-b";                                                             // la consulta llega con otro modelo
        assertStatus(semantic(student, "fotosintesis"), "NOT_READY");
    }

    @Test
    void differentDimensionsAreIgnored() {
        String a = rootOf(student, forum(), createTopicOk(student, "Uno", "fotosintesis"));
        String b = rootOf(student, forum(), createTopicOk(student, "Dos", "fotosintesis"));
        index();
        tenantSql(j -> j.update("UPDATE forum_post_embedding SET dimensions = 4, vector = '{1,0,0,0.1}', norm = 1.005 WHERE post_id = ?::uuid", a));
        assertThat(postIds(semantic(student, "fotosintesis"))).containsExactly(b);

        dims = 4;                                                                       // mismo modelo, consulta de 4 dimensiones
        assertThat(postIds(semantic(student, "fotosintesis"))).containsExactly(a);
    }

    // ---------------------------------------------------------------- entrada y acceso

    @Test
    void queryValidation() {
        createTopicOk(student, "Tema", "fotosintesis");
        index();
        calls.clear();
        assertThat(semantic(student, null)).hasStatus(422);
        assertThat(semantic(student, "")).hasStatus(422);
        assertThat(semantic(student, "     ")).hasStatus(422);
        assertThat(semantic(student, "a")).hasStatus(422);
        assertThat(semantic(student, "   a   ")).hasStatus(422);
        assertThat(semantic(student, "x".repeat(101))).hasStatus(422);
        assertThat(semantic(student, "ab\u0000")).hasStatus(422);
        assertThat(semantic(student, "ab\u0007cd")).hasStatus(422);
        assertThat(semantic(student, "foto\nsintesis")).hasStatus(422);
        assertThat(calls).isEmpty();
        assertThat(semantic(student, " ab ")).hasStatusOk();
        assertThat(semantic(student, "x".repeat(100))).hasStatusOk();
    }

    @Test
    void unauthorizedOrOtherCourseOrOtherTenantIs404() {
        createTopicOk(student, "Privado", "fotosintesis privada");
        index();
        calls.clear();
        assertThat(semantic(outsider, "fotosintesis")).hasStatus(404);
        assertThat(semantic(outsider, "x")).hasStatus(404);                             // ni siquiera valida antes de autorizar
        assertThat(semantic(student, "/api/tenant/courses/" + UUID.randomUUID() + "/forum", "fotosintesis")).hasStatus(404);
        assertThat(semantic(student, space(UUID.randomUUID()), "fotosintesis")).hasStatus(404);

        // un espacio de otro curso por la ruta de este: 404
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        String otherWall = TenantApi.json(api.get(admin, "/api/tenant/courses/" + other + "/forum/space"), "$.spaceId");
        assertThat(semantic(admin, space(otherWall), "fotosintesis")).hasStatus(404);

        TestFixtures.ProvisionedTenant foreign = fixtures.provision("foro-sem");
        TenantApi foreignApi = new TenantApi(mvc, foreign.host());
        String foreignAdmin = foreignApi.login(foreign.adminEmail(), foreign.adminPassword());
        assertThat(semanticAt(foreign.host(), foreignAdmin, forum(), "fotosintesis")).hasStatus(404);
        assertThat(calls).isEmpty();
    }

    @Test
    void worksOnWallActivityAndVideoSpacesBySpaceRoute() {
        String wallRoot = rootOf(student, forum(), createTopicOk(student, "Muro", "fotosintesis del muro"));
        String activity = activitySpace("Debate").toString();
        String actTopic = createTopicOk(student, space(activity), "Hilo", "fotosintesis en la actividad");
        String actRoot = rootOf(student, space(activity), actTopic);
        String video = TenantApi.json(api.get(student, forum() + "/video/by-item/" + visibleS3Video()), "$.spaceId");
        var c = api.post(student, space(video) + "/topics", "{\"body\":\"fotosintesis en el minuto\",\"videoSecond\":5}");
        assertThat(c).hasStatus(201);
        String videoRoot = rootOf(student, space(video), TenantApi.json(c, "$.topic.id"));
        index();

        assertThat(parity(student2, forum(), "fotosintesis")).containsExactly(wallRoot);
        assertThat(parity(student2, space(activity), "fotosintesis")).containsExactly(actRoot);
        assertThat(parity(student2, space(video), "fotosintesis")).containsExactly(videoRoot);
        String wallId = TenantApi.json(api.get(student, forum() + "/space"), "$.spaceId");
        assertThat(postIds(semantic(student2, space(wallId), "fotosintesis"))).containsExactly(wallRoot);
    }

    // ---------------------------------------------------------------- paridad de visibilidad con la búsqueda por palabras

    @Test
    void hiddenAndDeletedPostsNeverAppear() {
        String topicId = createTopicOk(student, "Biologia", "Raiz del tema");
        String root = rootOf(student, forum(), topicId);
        String hidden = replyIn(student2, forum(), topicId, root, "fotosintesis ofensiva");
        String tomb = replyIn(student2, forum(), topicId, root, "fotosintesis borrada con respuestas");
        replyIn(student, forum(), topicId, tomb, "Respuesta al borrado");
        String gone = replyIn(student2, forum(), topicId, root, "fotosintesis borrada sin respuestas");
        String visible = replyIn(student2, forum(), topicId, root, "fotosintesis visible");
        index();                                                                        // los vectores existen y se conservan
        assertThat(parity(student, forum(), "fotosintesis")).hasSize(4);

        assertThat(api.post(teacher, post(hidden) + "/hide", "{}")).hasStatusOk();
        assertThat(api.delete(student2, post(tomb))).hasStatus(204);
        assertThat(api.delete(student2, post(gone))).hasStatus(204);
        int[] kept = new int[1];
        tenantSql(j -> kept[0] = j.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id IN (?::uuid, ?::uuid)",
                Integer.class, hidden, tomb));
        assertThat(kept[0]).as("la búsqueda no se fía de que la fila del vector siga siendo visible").isEqualTo(2);

        for (String token : List.of(student, student2, teacher, admin)) {             // también moderadores y la autora
            var r = semantic(token, "fotosintesis");
            assertThat(postIds(r)).containsExactly(visible);
            assertThat(TenantApi.body(r)).doesNotContain("ofensiva").doesNotContain("borrada");
            assertThat(parity(token, forum(), "fotosintesis")).containsExactly(visible);
        }
    }

    @Test
    void moderatorDoesNotSeeHiddenEither() {
        String topicId = createTopicOk(student, "Tema", "fotosintesis raiz");
        String root = rootOf(student, forum(), topicId);
        String hidden = replyIn(student2, forum(), topicId, root, "fotosintesis oculta");
        index();
        assertThat(api.post(teacher, post(hidden) + "/hide", "{}")).hasStatusOk();
        for (String token : List.of(teacher, admin, student2)) {
            assertThat(parity(token, forum(), "fotosintesis")).containsExactly(root);
        }
    }

    @Test
    void respondFirstRestrictedStudentSeesOnlyWhatLexicalSearchShows() {
        String sp = activityWith("RESPOND_FIRST", "Consigna sobre fotosintesis");
        String base = space(sp);
        String seed = TenantApi.json(api.get(teacher, base + "/topics"), "$.items[0].id");
        String prompt = rootOf(teacher, base, seed);
        String other = replyIn(student2, base, seed, prompt, "Respuesta de la otra alumna sobre fotosintesis");
        String teacherTopic = createTopicOk(teacher, base, "Extra", "Material extra de fotosintesis");
        String teacherRoot = rootOf(teacher, base, teacherTopic);
        index();

        // restringida: solo la consigna, igual que la búsqueda por palabras
        var r = semantic(student, base, "fotosintesis");
        assertThat(parity(student, base, "fotosintesis")).containsExactly(prompt);
        assertThat(TenantApi.body(r)).doesNotContain(other).doesNotContain("otra alumna").doesNotContain(teacherTopic);
        assertThat(parity(teacher, base, "fotosintesis")).containsExactlyInAnyOrder(prompt, other, teacherRoot);

        String own = replyIn(student, base, seed, prompt, "Ya respondo con fotosintesis");
        index();
        assertThat(parity(student, base, "fotosintesis")).containsExactlyInAnyOrder(prompt, other, teacherRoot, own);
    }

    @Test
    void replyOfTopicWithHiddenRootFollowsRuleR8() {
        String topicId = createTopicOk(student, "Criptografia secreta", "fotosintesis en la raiz");
        String root = rootOf(student, forum(), topicId);
        String reply = replyIn(student2, forum(), topicId, root, "fotosintesis en la respuesta");
        index();
        assertThat(api.post(teacher, post(root) + "/hide", "{}")).hasStatusOk();

        var asStudent2 = semantic(student2, "fotosintesis");
        assertThat(parity(student2, forum(), "fotosintesis")).containsExactly(reply);
        assertThat(TenantApi.<Object>json(asStudent2, "$.items[0].topicTitle")).isNull();
        assertThat(TenantApi.body(asStudent2)).doesNotContain("Criptografia").doesNotContain("en la raiz");

        for (String token : List.of(teacher, student)) {                              // quien modera y la autora de la raíz
            var r = semantic(token, "fotosintesis");
            assertThat(parity(token, forum(), "fotosintesis")).containsExactly(reply);
            assertThat(TenantApi.<String>json(r, "$.items[0].topicTitle")).isEqualTo("Criptografia secreta");
        }
    }

    @Test
    void titleOfHiddenRootIsNeverReturned() {
        String topicId = createTopicOk(student, "Fotosintesis secreta", "Cuerpo neutro de la raiz");
        String root = rootOf(student, forum(), topicId);
        index();
        assertThat(postIds(semantic(student2, "fotosintesis"))).containsExactly(root);  // el título forma parte del texto indexado
        assertThat(api.post(teacher, post(root) + "/hide", "{}")).hasStatusOk();

        for (String token : List.of(student2, teacher, student)) {
            var r = semantic(token, "fotosintesis");
            assertThat(postIds(r)).isEmpty();                                           // ni siquiera como acierto de título
            assertThat(TenantApi.body(r)).doesNotContain("secreta").doesNotContain(topicId);
        }
        // la búsqueda por palabras sí da el acierto de título a quien modera (regla R8): la semántica no tiene esa clase
        var lexicalTeacher = mvc.get().uri(forum() + "/search").header("Host", t.host()).header("Authorization", "Bearer " + teacher)
                .param("q", "fotosintesis").exchange();
        assertThat(TenantApi.<List<String>>json(lexicalTeacher, "$.items[*].topicId")).containsExactly(topicId);
    }

    @Test
    void otherSpacesPostsNeverAppear() {
        String mine = rootOf(student, forum(), createTopicOk(student, "Propio", "fotosintesis aqui"));
        String activity = activitySpace("Otra actividad").toString();
        String actRoot = rootOf(student, space(activity), createTopicOk(student, space(activity), "Hilo", "fotosintesis en la actividad"));

        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        String otherForum = "/api/tenant/courses/" + other + "/forum";
        String otherRoot = rootOf(student, otherForum, createTopicOk(student, otherForum, "Curso 2", "fotosintesis en el curso 2"));
        index();

        assertThat(parity(student, forum(), "fotosintesis")).containsExactly(mine);
        assertThat(parity(student, otherForum, "fotosintesis")).containsExactly(otherRoot);
        assertThat(parity(student, space(activity), "fotosintesis")).containsExactly(actRoot);

        // una fila de vector que dijera otro espacio no basta: manda el tema del mensaje
        String wall = TenantApi.json(api.get(student, forum() + "/space"), "$.spaceId");
        tenantSql(j -> j.update("UPDATE forum_post_embedding SET space_id = ?::uuid WHERE post_id IN (?::uuid, ?::uuid)",
                wall, actRoot, otherRoot));
        assertThat(postIds(semantic(student, "fotosintesis"))).containsExactly(mine);
    }
}
