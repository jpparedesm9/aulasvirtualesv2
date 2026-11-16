package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiStatus;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.forum.internal.SpaceView.Kind;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Indexado por lotes de la búsqueda semántica (spec §5–§6, Task 2). Proveedor de embeddings falso y determinista: vectores de 8
 * dimensiones derivados del SHA-256 del texto y modelo configurable por prueba. Lotes de 3 y tope de 7 por pasada en toda la clase.
 * Los datos se siembran con el superusuario (sin RLS) en instituciones propias de cada prueba; toda cuenta se acota a sus mensajes.
 */
@ExtendWith(OutputCaptureExtension.class)
// tick de 1 ms: la sonda memorizada (un tick) no oculta en estas pruebas los cambios de modelo entre pasadas seguidas
@TestPropertySource(properties = {"app.forum.semantic.batch-size=3", "app.forum.semantic.max-per-tenant-per-tick=7",
        "app.forum.semantic.tick=PT0.001S"})
class SemanticIndexJobsTest extends AbstractIntegrationTest {

    static final String PROBE = "sonda";

    @MockitoBean AiGateway ai;
    @Autowired SemanticIndexJobs jobs;
    @Autowired EmbeddingStore store;
    @Autowired SemanticProperties props;
    @Autowired PlatformTransactionManager txManager;
    @Autowired DataSource dataSource;
    @Autowired ApplicationContext context;
    @Autowired Environment env;
    @Autowired Entitlements entitlements;

    SingleConnectionDataSource ds;
    JdbcTemplate su;
    final List<UUID> tenants = new ArrayList<>();
    int age = 100_000;

    // ---------------------------------------------------------------- proveedor falso
    volatile String model;
    volatile int dims;
    /** Textos de cada llamada a embed que no es la sonda, en orden. */
    final List<List<String>> calls = new CopyOnWriteArrayList<>();
    /** Primer texto de cada llamada (incluida la sonda). */
    final List<List<String>> allCalls = new CopyOnWriteArrayList<>();
    /** ¿Había transacción activa en el hilo en cada llamada? */
    final List<Boolean> txActive = new CopyOnWriteArrayList<>();
    volatile Consumer<List<String>> during;
    volatile Function<String, float[]> vectors;

    @BeforeEach
    void setUp() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        su = new JdbcTemplate(ds);
        model = "modelo-a";
        dims = 8;
        during = texts -> { };
        vectors = null;
        when(ai.status()).thenReturn(new AiStatus(false, false, true));
        when(ai.embed(any())).thenAnswer(inv -> fake(inv.getArgument(0)));
    }

    @AfterEach
    void cleanUp() {
        for (UUID t : tenants) su.update("DELETE FROM tenant WHERE id = ?", t);
        ds.destroy();
    }

    EmbeddingResponse fake(EmbeddingRequest req) {
        boolean active = TransactionSynchronizationManager.isActualTransactionActive();
        txActive.add(active);
        if (active) throw new IllegalStateException("embed dentro de una transacción");   // como el gateway real
        allCalls.add(req.texts());
        String m = model;
        int d = dims;
        if (!req.texts().equals(List.of(PROBE))) {
            calls.add(req.texts());
            during.accept(req.texts());
        }
        List<float[]> out = new ArrayList<>();
        for (String t : req.texts()) out.add(vectors != null ? vectors.apply(t) : vector(t, d));
        return new EmbeddingResponse(out, m, d, 0);
    }

    static float[] vector(String text, int d) {
        byte[] h = sha(text);
        float[] v = new float[d];
        for (int i = 0; i < d; i++) v[i] = ((h[i] & 0xff) - 127.5f) / 128f;
        return v;
    }

    static byte[] sha(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- siembra (superusuario)
    record Course(UUID tenant, UUID course, UUID wall) { }

    /** {@code source}: hash del texto fuente que debe quedar en {@code text_hash}. */
    record Post(UUID id, UUID topic, UUID space, String text, byte[] source) { }

    Course institution(String tag) {
        UUID tenant = UUID.randomUUID();
        su.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'Semántica', 'ACTIVE')", tenant, tag + tenant.toString().substring(0, 8));
        tenants.add(tenant);
        UUID course = UUID.randomUUID();
        Long node = su.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        su.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'S1', 'Semántica')", course, tenant, node);
        return new Course(tenant, course, space(tenant, course, "WALL"));
    }

    UUID space(UUID tenant, UUID course, String kind) {
        UUID id = UUID.randomUUID();
        su.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, ?)", id, tenant, course, kind);
        return id;
    }

    /** Tema nuevo (más reciente que todo lo anterior) con su raíz. */
    Post root(Course c, UUID space, String title, String body) {
        UUID topic = UUID.randomUUID();
        su.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, title) VALUES (?, ?, ?, 'GENERAL', ?)", topic, c.tenant(), space, title);
        UUID id = insertPost(c.tenant(), topic, null, 0, body);
        boolean video = su.queryForObject("SELECT kind = 'VIDEO' FROM forum_space WHERE id = ?", Boolean.class, space);
        Kind kind = video ? Kind.VIDEO : Kind.WALL;
        return new Post(id, topic, space, SemanticText.of(title, body, true, kind).orElse(null), SemanticText.sourceHash(title, body, true, kind));
    }

    Post root(Course c, String title, String body) { return root(c, c.wall(), title, body); }

    Post reply(Course c, Post parent, String body) {
        UUID id = insertPost(c.tenant(), parent.topic(), parent.id(), 1, body);
        return new Post(id, parent.topic(), parent.space(), SemanticText.of(null, body, false, Kind.WALL).orElse(null),
                SemanticText.sourceHash(null, body, false, Kind.WALL));
    }

    UUID insertPost(UUID tenant, UUID topic, UUID parent, int depth, String body) {
        UUID id = UUID.randomUUID();
        su.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, body, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, now() - make_interval(secs => ?))", id, tenant, topic, parent, depth, body, age--);
        return id;
    }

    /** Fila guardada del mensaje (null si no hay). */
    Map<String, Object> row(Post p) {
        List<Map<String, Object>> rows = su.queryForList(
                "SELECT tenant_id, space_id, model_id, dimensions, vector::text AS vector, norm, text_hash FROM forum_post_embedding WHERE post_id = ?", p.id());
        return rows.isEmpty() ? null : rows.get(0);
    }

    String modelOf(Post p) {
        Map<String, Object> r = row(p);
        return r == null ? null : (String) r.get("model_id");
    }

    void tick(Course c) { TenantContext.runAs(c.tenant(), () -> jobs.tick()); }

    List<Integer> batchSizes() { return calls.stream().map(List::size).toList(); }

    List<String> embedded() { return calls.stream().flatMap(List::stream).toList(); }

    void clearCalls() {
        calls.clear();
        allCalls.clear();
    }

    List<Post> posts(Course c, int n) {
        List<Post> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(root(c, "Tema " + i, "Cuerpo del mensaje número " + i));
        return out;
    }

    // ---------------------------------------------------------------- pruebas

    @Test
    void probeDetectsAModelChangeWithoutNewPosts() {
        Course c = institution("smp");
        List<Post> ps = posts(c, 2);
        tick(c);
        assertThat(allCalls.get(0)).as("la pasada empieza con la sonda").containsExactly(PROBE);
        assertThat(ps).allSatisfy(p -> assertThat(modelOf(p)).isEqualTo("modelo-a"));

        clearCalls();
        model = "modelo-b";   // ningún mensaje nuevo: solo la sonda delata el cambio
        tick(c);

        assertThat(allCalls.get(0)).containsExactly(PROBE);
        assertThat(embedded()).containsExactlyInAnyOrder(ps.get(0).text(), ps.get(1).text());
        assertThat(ps).allSatisfy(p -> assertThat(modelOf(p)).isEqualTo("modelo-b"));
    }

    @Test
    void indexesPendingPostsInBatches() {
        Course c = institution("smi");
        Post first = root(c, "Entrega tardía", "¿Se puede subir la tarea después del plazo?");
        Post answer = reply(c, first, "Sí, hasta el viernes con penalización.");
        UUID activity = space(c.tenant(), c.course(), "ACTIVITY");
        Post debate = root(c, activity, "Debate", "Mi postura sobre el tema propuesto");
        UUID video = space(c.tenant(), c.course(), "VIDEO");
        Post minute = root(c, video, "3:42", "No entiendo este paso del vídeo");
        Post last = root(c, "Último", "Mensaje más reciente de todos");

        tick(c);

        assertThat(batchSizes()).containsExactly(3, 2);
        assertThat(calls.get(0)).as("los más recientes primero").containsExactly(last.text(), minute.text(), debate.text());
        assertThat(minute.text()).isEqualTo("No entiendo este paso del vídeo");
        for (Post p : List.of(first, answer, debate, minute, last)) {
            Map<String, Object> r = row(p);
            assertThat(r).as(p.text()).isNotNull();
            assertThat(r.get("tenant_id")).isEqualTo(c.tenant());
            assertThat(r.get("space_id")).isEqualTo(p.space());
            assertThat(r.get("model_id")).isEqualTo("modelo-a");
            assertThat(r.get("dimensions")).isEqualTo(8);
            assertThat((byte[]) r.get("text_hash")).isEqualTo(p.source());
            float[] v = vector(p.text(), 8);
            double sum = 0;
            for (float x : v) sum += (double) x * x;
            assertThat(((Number) r.get("norm")).doubleValue()).isCloseTo(Math.sqrt(sum), org.assertj.core.data.Offset.offset(1e-5));
            String[] stored = ((String) r.get("vector")).replaceAll("[{}]", "").split(",");
            assertThat(stored).hasSize(8);
            for (int i = 0; i < 8; i++) assertThat(Float.parseFloat(stored[i])).isEqualTo(v[i]);
        }
    }

    @Test
    void isIdempotent() {
        Course c = institution("smd");
        List<Post> ps = posts(c, 4);
        tick(c);
        clearCalls();

        tick(c);

        assertThat(calls).as("la segunda pasada solo llama a la sonda").isEmpty();
        assertThat(allCalls).containsExactly(List.of(PROBE));
        assertThat(ps).allSatisfy(p -> assertThat(modelOf(p)).isEqualTo("modelo-a"));
    }

    @Test
    void reindexesAnEditedPost() {
        Course c = institution("sme");
        Post topic = root(c, "Plazo", "¿Cuándo vence la entrega?");
        Post answer = reply(c, topic, "El lunes a medianoche.");
        Post untouched = root(c, "Otro", "Mensaje que no cambia nunca");
        tick(c);
        clearCalls();

        su.update("UPDATE forum_post SET body = 'El martes a medianoche.', edited_at = now() WHERE id = ?", answer.id());
        su.update("UPDATE forum_topic SET title = 'Plazo de entrega' WHERE id = ?", topic.topic());   // el título no marca edited_at
        tick(c);

        String newAnswer = "El martes a medianoche.";
        String newRoot = "Plazo de entrega\n\n¿Cuándo vence la entrega?";
        assertThat(embedded()).containsExactlyInAnyOrder(newAnswer, newRoot);
        assertThat((byte[]) row(answer).get("text_hash")).isEqualTo(SemanticText.sourceHash(null, newAnswer, false, Kind.WALL));
        assertThat((byte[]) row(topic).get("text_hash")).isEqualTo(SemanticText.sourceHash("Plazo de entrega", "¿Cuándo vence la entrega?", true, Kind.WALL));
        assertThat((byte[]) row(untouched).get("text_hash")).isEqualTo(untouched.source());

        clearCalls();
        tick(c);
        assertThat(calls).isEmpty();
    }

    @Test
    void ignoresHiddenAndDeletedPosts() {
        Course c = institution("smh");
        Post visible = root(c, "Visible", "Este sí se indexa");
        Post hidden = reply(c, visible, "Mensaje oculto por moderación");
        Post deleted = reply(c, visible, "Mensaje eliminado por su autor");
        Post shortOne = reply(c, visible, "ok");
        su.update("UPDATE forum_post SET hidden_at = now() WHERE id = ?", hidden.id());
        su.update("UPDATE forum_post SET deleted_at = now(), body = '[mensaje eliminado]' WHERE id = ?", deleted.id());

        tick(c);

        assertThat(embedded()).containsExactly(visible.text());
        assertThat(row(visible)).isNotNull();
        assertThat(row(hidden)).isNull();
        assertThat(row(deleted)).isNull();
        assertThat(row(shortOne)).isNull();

        clearCalls();
        tick(c);
        assertThat(calls).as("lo corto no se vuelve a pedir").isEmpty();
    }

    @Test
    void postHiddenBetweenReadAndSaveIsNotSaved() {
        Course c = institution("smr");
        Post topic = root(c, "Carrera", "Mensaje raíz del tema");
        Post toHide = reply(c, topic, "Se ocultará durante el embed");
        Post toEdit = reply(c, topic, "Se editará durante el embed");
        Post toDelete = reply(c, topic, "Se borrará durante el embed");
        // Los cuatro caben en dos lotes (3 + 1): los cambios ocurren durante la primera llamada.
        boolean[] done = {false};
        during = texts -> {
            if (done[0]) return;
            done[0] = true;
            su.update("UPDATE forum_post SET hidden_at = now() WHERE id = ?", toHide.id());
            su.update("UPDATE forum_post SET body = 'Texto editado después', edited_at = now() WHERE id = ?", toEdit.id());
            su.update("DELETE FROM forum_post WHERE id = ?", toDelete.id());
        };

        assertThatCode(() -> tick(c)).doesNotThrowAnyException();

        assertThat(row(toHide)).as("oculto entre la lectura y el guardado").isNull();
        assertThat(row(toDelete)).as("borrado entre la lectura y el guardado").isNull();
        assertThat(row(topic)).isNotNull();
        assertThat((byte[]) row(toEdit).get("text_hash")).as("se guarda con el hash de lo embebido")
                .isEqualTo(toEdit.source());

        clearCalls();
        tick(c);
        assertThat(embedded()).as("la siguiente pasada lo reindexa").containsExactly("Texto editado después");
        assertThat((byte[]) row(toEdit).get("text_hash")).isEqualTo(SemanticText.sourceHash(null, "Texto editado después", false, Kind.WALL));
        assertThat(row(toHide)).isNull();
    }

    @Test
    void respectsBatchSizeAndPerTickCap() {
        Course c = institution("smc");
        List<Post> ps = posts(c, 9);
        assertThat(props.batchSize()).isEqualTo(3);
        assertThat(props.maxPerTenantPerTick()).isEqualTo(7);

        tick(c);
        assertThat(batchSizes()).containsExactly(3, 3, 1);
        assertThat(ps.stream().filter(p -> row(p) != null).count()).isEqualTo(7);
        assertThat(row(ps.get(0))).as("los dos más antiguos esperan").isNull();
        assertThat(row(ps.get(1))).isNull();

        clearCalls();
        tick(c);
        assertThat(batchSizes()).containsExactly(2);
        assertThat(ps).allSatisfy(p -> assertThat(row(p)).isNotNull());
    }

    @Test
    void doesNothingWhenEmbeddingStatusIsOff() {
        Course c = institution("smo");
        Post p = root(c, "Apagado", "La IA de embeddings está apagada");
        when(ai.status()).thenReturn(new AiStatus(true, true, false));

        tick(c);

        verify(ai, never()).embed(any());
        assertThat(row(p)).isNull();

        // y con app.forum.semantic.enabled=false ni siquiera se consulta el estado
        AiGateway off = mock(AiGateway.class);
        SemanticProperties disabled = bind(Map.of("app.forum.semantic.enabled", "false"));
        TenantContext.runAs(c.tenant(), () -> new SemanticIndexJobs(store, off, disabled, txManager).tick());
        verifyNoInteractions(off);
        assertThat(row(p)).isNull();
    }

    @Test
    void aiBusyEndsThePassWithoutError() {
        Course c = institution("smb");
        List<Post> ps = posts(c, 5);
        int[] n = {0};
        during = texts -> {
            if (++n[0] == 2) throw new DomainException(ErrorCode.AI_BUSY);
        };

        assertThatCode(() -> tick(c)).doesNotThrowAnyException();
        assertThat(batchSizes()).containsExactly(3, 2);
        assertThat(ps.stream().filter(p -> row(p) != null).count()).as("lo guardado antes del fallo se conserva").isEqualTo(3);

        during = texts -> { };
        clearCalls();
        tick(c);
        assertThat(batchSizes()).containsExactly(2);
        assertThat(ps).allSatisfy(p -> assertThat(row(p)).isNotNull());
    }

    @Test
    void gatewayFailureNeverEscapes() {
        Course c = institution("smf");
        Post p = root(c, "Fallos", "El proveedor falla de muchas maneras");
        List<RuntimeException> failures = List.of(new RuntimeException("caído"), new IllegalStateException("tx"),
                new DomainException(ErrorCode.AI_NOT_CONFIGURED), new DomainException(ErrorCode.AI_PROVIDER_ERROR),
                new DomainException(ErrorCode.AI_INPUT_TOO_LARGE), new DomainException(ErrorCode.AI_BUSY));
        for (RuntimeException failure : failures) {
            // en la sonda
            doThrow(failure).when(ai).embed(any());
            assertThatCode(() -> tick(c)).as("sonda: " + failure).doesNotThrowAnyException();
            // en el lote
            doAnswer(inv -> fake(inv.getArgument(0))).when(ai).embed(any());
            during = texts -> { throw failure; };
            assertThatCode(() -> tick(c)).as("lote: " + failure).doesNotThrowAnyException();
            during = texts -> { };
        }
        doThrow(new RuntimeException("estado")).when(ai).status();
        assertThatCode(() -> tick(c)).doesNotThrowAnyException();
        assertThat(row(p)).isNull();
    }

    @Test
    void modelChangeReindexesAndKeepsOldRowsIgnorable() {
        Course c = institution("smm");
        List<Post> ps = posts(c, 9);
        tick(c);
        tick(c);
        assertThat(ps).allSatisfy(p -> assertThat(modelOf(p)).isEqualTo("modelo-a"));

        model = "modelo-b";
        dims = 6;
        tick(c);
        long replaced = ps.stream().filter(p -> "modelo-b".equals(modelOf(p))).count();
        assertThat(replaced).isEqualTo(7);
        assertThat(ps.stream().filter(p -> "modelo-a".equals(modelOf(p))))
                .as("las filas del modelo anterior siguen ahí (la búsqueda las ignora) hasta reemplazarse")
                .hasSize(2)
                .allSatisfy(p -> assertThat(row(p).get("dimensions")).isEqualTo(8));
        assertThat(ps.stream().filter(p -> "modelo-b".equals(modelOf(p))))
                .allSatisfy(p -> assertThat(row(p).get("dimensions")).isEqualTo(6));

        tick(c);
        assertThat(ps).allSatisfy(p -> {
            assertThat(modelOf(p)).isEqualTo("modelo-b");
            assertThat(row(p).get("dimensions")).isEqualTo(6);
        });
        // una fila por mensaje
        assertThat(su.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id = ANY(?::uuid[])", Long.class,
                "{" + String.join(",", ps.stream().map(p -> p.id().toString()).toList()) + "}")).isEqualTo(9L);
    }

    @Test
    void wrongDimensionsOrZeroNormOrNaNIsDiscarded(CapturedOutput output) {
        Course c = institution("smv");
        Post shortV = root(c, "A", "VECTOR_CORTO secreto alfa");
        Post zero = root(c, "B", "VECTOR_CERO secreto beta");
        Post nan = root(c, "C", "VECTOR_NAN secreto gamma");
        Post inf = root(c, "D", "VECTOR_INF secreto delta");
        Post huge = root(c, "E", "VECTOR_ENORME secreto épsilon");
        Post good = root(c, "F", "VECTOR_BUENO secreto zeta");
        vectors = t -> {
            float[] v = vector(t, 8);
            if (t.contains("VECTOR_CORTO")) return Arrays.copyOf(v, 7);
            if (t.contains("VECTOR_CERO")) return new float[8];
            if (t.contains("VECTOR_NAN")) v[3] = Float.NaN;
            if (t.contains("VECTOR_INF")) v[5] = Float.NEGATIVE_INFINITY;
            if (t.contains("VECTOR_ENORME")) Arrays.fill(v, 3.0e38f);   // norma > Float.MAX_VALUE: no cabe en real
            return v;
        };

        assertThatCode(() -> tick(c)).doesNotThrowAnyException();

        assertThat(row(good)).isNotNull();
        for (Post p : List.of(shortV, zero, nan, inf, huge)) assertThat(row(p)).as(p.text()).isNull();
        assertThat(output).contains("descartados");
        assertThat(output.getAll()).doesNotContain("secreto").doesNotContain("VECTOR_");

        // respuesta incoherente: dimensiones declaradas distintas de las reales, o menos vectores que textos
        Post later = root(c, "G", "Llega después de los vectores rotos");
        vectors = null;
        doAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            if (req.texts().equals(List.of(PROBE))) return fake(req);
            return new EmbeddingResponse(req.texts().stream().map(t -> vector(t, 6)).toList(), "modelo-a", 8, 0);
        }).when(ai).embed(any());
        tick(c);
        assertThat(row(later)).isNull();
        doAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            if (req.texts().equals(List.of(PROBE))) return fake(req);
            return new EmbeddingResponse(List.of(vector(req.texts().get(0), 8)), "modelo-a", 8, 0);
        }).when(ai).embed(any());
        tick(c);
        assertThat(row(later)).isNull();
        assertThat(output.getAll()).doesNotContain("Llega después");
    }

    @Test
    void embedIsNeverCalledInsideATransaction() {
        Course c = institution("smt");
        List<Post> ps = posts(c, 5);
        tick(c);
        tick(c);
        assertThat(txActive).hasSizeGreaterThanOrEqualTo(4).containsOnly(false);
        assertThat(ps).allSatisfy(p -> assertThat(row(p)).isNotNull());
    }

    @Test
    void oneTenantFailureDoesNotStopTheOthers() {
        Course broken = institution("smx");
        Course ok = institution("smy");
        Post brokenPost = root(broken, "Rota", "Institución cuyo proveedor falla");
        Post okPost = root(ok, "Sana", "Institución que sí se indexa");
        doAnswer(inv -> {
            if (broken.tenant().equals(TenantContext.current().orElse(null))) throw new RuntimeException("proveedor caído");
            return fake(inv.getArgument(0));
        }).when(ai).embed(any());
        TenantLookup lookup = mock(TenantLookup.class);
        when(lookup.activeTenantIds()).thenReturn(List.of(broken.tenant(), ok.tenant()));

        new SemanticIndexScheduler(lookup, jobs, props, entitlements).tick();
        assertThat(row(brokenPost)).isNull();
        assertThat(row(okPost)).isNotNull();

        // y una excepción que escapara de la pasada de una institución tampoco detiene a las demás
        Post okPost2 = root(ok, "Sana 2", "Otro mensaje de la institución sana");
        SemanticIndexJobs flaky = spy(jobs);
        doThrow(new IllegalStateException("boom")).doCallRealMethod().when(flaky).tick();
        new SemanticIndexScheduler(lookup, flaky, props, entitlements).tick();
        assertThat(row(okPost2)).isNotNull();
    }

    @Test
    void twoConcurrentPassesLeaveOneRowPerPost() throws Exception {
        Course c = institution("smq");
        List<Post> ps = posts(c, 3);
        CountDownLatch bothRead = new CountDownLatch(2);
        during = texts -> {
            bothRead.countDown();
            try {
                assertThat(bothRead.await(20, TimeUnit.SECONDS)).as("las dos pasadas leyeron el mismo lote").isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 2; i++) runs.add(pool.submit(() -> tick(c)));
            for (Future<?> f : runs) f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(batchSizes()).as("ambas pasadas embebieron el lote").containsExactly(3, 3);
        String ids = "{" + String.join(",", ps.stream().map(p -> p.id().toString()).toList()) + "}";
        assertThat(su.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id = ANY(?::uuid[])", Long.class, ids)).isEqualTo(3L);
        assertThat(ps).allSatisfy(p -> assertThat((byte[]) row(p).get("text_hash")).isEqualTo(p.source()));
    }

    @Test
    void rlsKeepsTenantsApart() {
        Course a = institution("sma");
        Course b = institution("smz");
        Post pa = root(a, "De A", "Mensaje de la institución A");
        Post pb = root(b, "De B", "Mensaje de la institución B");

        tick(a);
        assertThat(embedded()).containsExactly(pa.text());
        assertThat(row(pa)).isNotNull();
        assertThat(row(pb)).isNull();

        tick(b);
        assertThat(row(pb)).isNotNull();
        assertThat(row(pb).get("tenant_id")).isEqualTo(b.tenant());

        // con la conexión de la aplicación, A no ve la fila de B
        Long seen = new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            JdbcTemplate app = new JdbcTemplate(dataSource);
            app.execute("SELECT set_config('app.tenant_id', '" + a.tenant() + "', true)");
            return app.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id IN (?, ?)", Long.class, pa.id(), pb.id());
        });
        assertThat(seen).isEqualTo(1L);
    }

    @Test
    void schedulerIsDisabledByProperty() {
        assertThat(context.getBeanProvider(SemanticIndexScheduler.class).getIfAvailable())
                .as("app.scheduling.enabled=false en los tests").isNull();

        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(TenantLookup.class, () -> mock(TenantLookup.class))
                .withBean(SemanticIndexJobs.class, () -> mock(SemanticIndexJobs.class))
                .withBean(Entitlements.class, () -> mock(Entitlements.class))
                .withBean(SemanticProperties.class, () -> bind(Map.of()))
                .withBean(cloud.aulasvirtuales.lms.shared.db.SessionTryLock.class, () -> cloud.aulasvirtuales.lms.shared.db.SessionTryLock.UNLOCKED)
                .withUserConfiguration(SemanticIndexScheduler.class);
        runner.withPropertyValues("app.scheduling.enabled=false").run(ctx -> assertThat(ctx).doesNotHaveBean(SemanticIndexScheduler.class));
        runner.withPropertyValues("app.scheduling.enabled=true").run(ctx -> assertThat(ctx).hasSingleBean(SemanticIndexScheduler.class));
        runner.run(ctx -> assertThat(ctx).hasSingleBean(SemanticIndexScheduler.class));

        // con app.forum.semantic.enabled=false el scheduler no recorre instituciones
        TenantLookup lookup = mock(TenantLookup.class);
        SemanticIndexJobs idle = mock(SemanticIndexJobs.class);
        Entitlements none = mock(Entitlements.class);
        new SemanticIndexScheduler(lookup, idle, bind(Map.of("app.forum.semantic.enabled", "false")), none).tick();
        verifyNoInteractions(lookup, idle, none);
    }

    @Test
    void schedulerSkipsInstitutionsWhoseEntitlementHasNoAi() {
        Course free = institution("smf");
        Course paid = institution("smp");
        Post freePost = root(free, "Gratis", "Institución sin IA en su plan");
        Post paidPost = root(paid, "De pago", "Institución con IA en su plan");
        TenantLookup lookup = mock(TenantLookup.class);
        when(lookup.activeTenantIds()).thenReturn(List.of(free.tenant(), paid.tenant()));
        Entitlements gate = mock(Entitlements.class);
        when(gate.current(free.tenant())).thenReturn(new Entitlement("FREE", PlanKind.FREE, 5, 1, false, false, null, null, false));
        when(gate.current(paid.tenant())).thenReturn(new Entitlement("BASIC", PlanKind.COMMUNITY, 50, 1, true, false, null, null, false));

        new SemanticIndexScheduler(lookup, jobs, props, gate).tick();

        assertThat(row(freePost)).as("sin IA en el plan no se gasta embedding").isNull();
        assertThat(row(paidPost)).isNotNull();
        assertThat(embedded()).containsExactly(paidPost.text());
    }

    // ---------------------------------------------------------------- ronda 1 de revisión: coste estable, veneno, borrado, sonda

    @Test
    void sourceHashInJavaMatchesTheSqlFormula() {
        Course c = institution("smk");
        UUID video = space(c.tenant(), c.course(), "VIDEO");
        Post accented = root(c, "Título con ñ y 😀 ", "  Cuerpo con espacios y\r\nsaltos  ");
        Post answer = reply(c, accented, "Respuesta «normal»");
        Post minute = root(c, video, "3:42", "Comentario del minuto");
        for (Post p : List.of(accented, answer, minute)) {
            byte[] sql = su.queryForObject("SELECT " + EmbeddingStore.SOURCE_HASH + " FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id "
                    + "JOIN forum_space s ON s.id = t.space_id WHERE p.id = ?", byte[].class, p.id());
            assertThat(sql).as(p.text()).isEqualTo(p.source());
        }
    }

    @Test
    void steadyStatePassReadsNoPostsIntoJava() {
        Course c = institution("sms");
        Post topic = root(c, "Estable", "Raíz del tema estable");
        reply(c, topic, "Respuesta que no cambia");
        Post edited = reply(c, topic, "Respuesta editada una vez");
        Post shortOne = reply(c, topic, "ok");
        // pasan el prefiltro SQL (3+ caracteres) pero no tienen 3 letras o cifras: Java los aparta tras leerlos una vez
        Post bang = reply(c, topic, "ok!");
        Post thumbs = reply(c, topic, "👍👍👍");
        Post symbols = root(c, "¿?", "👍");
        root(c, space(c.tenant(), c.course(), "VIDEO"), "0:10", "Comentario de vídeo estable");
        su.update("UPDATE forum_post SET edited_at = now() WHERE id = ?", edited.id());
        tick(c);
        assertThat(embedded()).hasSize(4).doesNotContain("ok", "ok!", "👍👍👍");
        for (Post p : List.of(shortOne, bang, thumbs, symbols)) assertThat(row(p)).isNull();

        clearCalls();
        long before = store.candidatesRead();
        tick(c);
        assertThat(store.candidatesRead() - before).as("en régimen estable ninguna fila con título o cuerpo llega a Java").isZero();
        assertThat(calls).isEmpty();
    }

    @Test
    void pendingQueryPlanOn5000Posts() throws Exception {
        Course c = institution("sm5");
        su.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, title) "
                + "SELECT gen_random_uuid(), ?, ?, 'GENERAL', 'Tema ' || g FROM generate_series(1, 1000) g", c.tenant(), c.wall());
        su.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, body, created_at) "
                + "SELECT gen_random_uuid(), t.tenant_id, t.id, NULL, 0, 'Cuerpo de la raíz del ' || t.title, now() - random() * interval '30 days' "
                + "FROM forum_topic t WHERE t.space_id = ?", c.wall());
        su.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, body, created_at) "
                + "SELECT gen_random_uuid(), r.tenant_id, r.topic_id, r.id, 1, 'Respuesta ' || g || ' sobre ' || r.body, r.created_at + g * interval '1 minute' "
                + "FROM forum_post r JOIN forum_topic t ON t.id = r.topic_id, generate_series(1, 4) g WHERE t.space_id = ? AND r.depth = 0", c.wall());
        su.update("INSERT INTO forum_post_embedding(post_id, tenant_id, space_id, model_id, dimensions, vector, norm, text_hash) "
                + "SELECT p.id, p.tenant_id, t.space_id, 'modelo-a', 8, '{1,0,0,0,0,0,0,0}', 1, " + EmbeddingStore.SOURCE_HASH
                + " FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id JOIN forum_space s ON s.id = t.space_id WHERE t.space_id = ?", c.wall());
        assertThat(su.queryForObject("SELECT count(*) FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = ?",
                Long.class, c.wall())).isEqualTo(5000L);
        for (String table : List.of("forum_post", "forum_topic", "forum_space", "forum_post_embedding")) su.execute("ANALYZE " + table);

        long before = store.candidatesRead();
        long t0 = System.nanoTime();
        tick(c);
        long tickMs = (System.nanoTime() - t0) / 1_000_000;
        assertThat(store.candidatesRead() - before).as("5 000 mensajes al día: nada llega a Java").isZero();
        assertThat(calls).isEmpty();

        // un mensaje editado: solo ese llega a Java
        UUID one = su.queryForObject("SELECT p.id FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = ? AND p.depth = 1 LIMIT 1",
                UUID.class, c.wall());
        su.update("UPDATE forum_post SET body = 'Respuesta editada para el plan', edited_at = now() WHERE id = ?", one);
        before = store.candidatesRead();
        tick(c);
        assertThat(store.candidatesRead() - before).isEqualTo(1L);
        assertThat(embedded()).containsExactly("Respuesta editada para el plan");

        List<String> plan = new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(st -> {
            JdbcTemplate app = new JdbcTemplate(dataSource);
            app.execute("SELECT set_config('app.tenant_id', '" + c.tenant() + "', true)");
            return org.springframework.jdbc.core.simple.JdbcClient.create(app).sql("EXPLAIN (ANALYZE, BUFFERS) " + EmbeddingStore.pendingSql(false))
                    .param("tenant", c.tenant()).param("model", "modelo-a").param("dims", 8).param("exclude", "{}").param("sid", "{}").param("shash", "{}")
                    .param("page", 64)
                    .query(String.class).list();
        });
        String report = "tick en régimen estable sobre 5 000 mensajes: " + tickMs + " ms\n" + String.join("\n", plan) + "\n";
        java.nio.file.Files.writeString(java.nio.file.Path.of("target", "semantic-pending-explain.txt"), report);
        System.out.println("=== EXPLAIN pending (5 000 mensajes) ===\n" + report);
        // Lo habitual es recorrer el índice parcial forum_post_visible_recent_idx (LIMIT + ORDER BY created_at DESC). Con otras
        // estadísticas (p. ej. tras las demás pruebas del paquete) el planificador puede elegir legítimamente entrar por los temas del
        // espacio (forum_topic_wall_idx + forum_post_topic_idx) y ordenar; lo que nunca debe aparecer es un recorrido secuencial de
        // forum_post.
        String text = String.join("\n", plan);
        assertThat(text).doesNotContain("Seq Scan on forum_post p");
        assertThat(text).containsAnyOf("forum_post_visible_recent_idx on forum_post p", "forum_post_topic_idx on forum_post p");
    }

    @Test
    void poisonTextIsRetriedAloneAndBackedOff() {
        Course c = institution("smp2");
        List<Post> ps = new ArrayList<>();
        for (int i = 0; i < 5; i++) ps.add(root(c, "Tema " + i, i == 3 ? "VENENO que el proveedor rechaza" : "Cuerpo sano número " + i));
        Post poison = ps.get(3);
        doAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            if (req.texts().stream().anyMatch(t -> t.contains("VENENO"))) {
                calls.add(req.texts());
                throw new DomainException(ErrorCode.AI_PROVIDER_ERROR);
            }
            return fake(req);
        }).when(ai).embed(any());

        assertThatCode(() -> tick(c)).doesNotThrowAnyException();
        assertThat(ps.stream().filter(p -> p != poison)).allSatisfy(p -> assertThat(row(p)).as(p.text()).isNotNull());
        assertThat(row(poison)).isNull();

        clearCalls();
        tick(c);
        assertThat(embedded()).as("la siguiente pasada no reintenta el mensaje en espera").isEmpty();

        // si su texto cambia, sale de la espera
        su.update("UPDATE forum_post SET body = 'Texto ya aceptable', edited_at = now() WHERE id = ?", poison.id());
        tick(c);
        assertThat(embedded()).containsExactly("Tema 3\n\nTexto ya aceptable");
        assertThat(row(poison)).isNotNull();
    }

    @Test
    void twoPoisonPostsAtTheTopDoNotBlockTheTenant() {
        Course c = institution("smj");
        List<Post> healthy = posts(c, 3);
        Post p1 = root(c, "V1", "VENENO uno");
        Post p2 = root(c, "V2", "VENENO dos");
        doAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            if (req.texts().stream().anyMatch(t -> t.contains("VENENO"))) {
                calls.add(req.texts());
                throw new DomainException(ErrorCode.AI_PROVIDER_ERROR);
            }
            return fake(req);
        }).when(ai).embed(any());

        for (int i = 0; i < 5 && healthy.stream().anyMatch(p -> row(p) == null); i++) tick(c);

        assertThat(healthy).as("los sanos se indexan en pocas pasadas").allSatisfy(p -> assertThat(row(p)).isNotNull());
        assertThat(row(p1)).isNull();
        assertThat(row(p2)).isNull();
        clearCalls();
        tick(c);
        assertThat(calls).as("apartados tras %d pasadas fallando solos", SemanticIndexJobs.MAX_STRIKES).isEmpty();
    }

    @Test
    void midPassOutageParksNothingAndLimitsCalls() {
        Course c = institution("smu");
        List<Post> ps = posts(c, 6);
        int[] n = {0};
        during = texts -> {
            if (++n[0] >= 2) throw new DomainException(ErrorCode.AI_PROVIDER_ERROR);   // 429: lote 1 bien, después todo falla
        };
        assertThatCode(() -> tick(c)).doesNotThrowAnyException();
        assertThat(batchSizes()).as("lote 1, lote 2 y como mucho dos textos sueltos").containsExactly(3, 3, 1, 1);
        assertThat(ps.stream().filter(p -> row(p) != null).count()).isEqualTo(3);

        during = texts -> { };
        clearCalls();
        tick(c);
        assertThat(ps).as("nada quedó apartado").allSatisfy(p -> assertThat(row(p)).isNotNull());
    }

    @Test
    void providerDownBacksOffNothing() {
        Course c = institution("smw");
        List<Post> ps = posts(c, 3);
        during = texts -> { throw new DomainException(ErrorCode.AI_PROVIDER_ERROR); };
        assertThatCode(() -> tick(c)).doesNotThrowAnyException();
        assertThat(calls.size()).as("el lote y como mucho dos textos sueltos").isLessThanOrEqualTo(3);
        assertThat(ps).allSatisfy(p -> assertThat(row(p)).isNull());

        during = texts -> { };
        clearCalls();
        tick(c);
        assertThat(ps).as("nada quedó en espera por una caída general").allSatisfy(p -> assertThat(row(p)).isNotNull());
    }

    @Test
    void oneFailedSaveDoesNotRollBackTheBatch(@Autowired JdbcTemplate jdbcTemplate) {
        Course c = institution("smg");
        List<Post> ps = posts(c, 3);
        UUID gone = ps.get(1).id();
        EmbeddingStore failing = new EmbeddingStore(jdbcTemplate) {
            @Override
            boolean save(UUID postId, UUID spaceId, String modelId, int d, float[] vector, double norm, byte[] hash) {
                if (postId.equals(gone)) throw new org.springframework.dao.DataIntegrityViolationException("borrado entretanto");
                return super.save(postId, spaceId, modelId, d, vector, norm, hash);
            }
        };
        assertThatCode(() -> TenantContext.runAs(c.tenant(), () -> new SemanticIndexJobs(failing, ai, props, txManager).tick()))
                .doesNotThrowAnyException();
        assertThat(row(ps.get(0))).isNotNull();
        assertThat(row(ps.get(1))).isNull();
        assertThat(row(ps.get(2))).isNotNull();
    }

    @Test
    void probeIsMemoizedForATick() {
        Course a = institution("sm1");
        Course b = institution("sm2");
        Post pa = root(a, "A", "Mensaje de la institución A");
        Post pb = root(b, "B", "Mensaje de la institución B");
        SemanticIndexJobs memo = new SemanticIndexJobs(store, ai, bind(Map.of("app.forum.semantic.tick", "PT1H")), txManager);
        TenantContext.runAs(a.tenant(), memo::tick);
        TenantContext.runAs(b.tenant(), memo::tick);
        assertThat(allCalls.stream().filter(l -> l.equals(List.of(PROBE)))).as("una sola sonda para las dos instituciones").hasSize(1);
        verify(ai, org.mockito.Mockito.times(2)).status();
        assertThat(row(pa)).isNotNull();
        assertThat(row(pb)).isNotNull();
    }

    // ---------------------------------------------------------------- propiedades

    /** Sin @Configuration: una clase anidada con ella reemplazaría la configuración de @SpringBootTest. */
    @EnableConfigurationProperties(SemanticProperties.class)
    static class PropsConfig { }

    static SemanticProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("app.forum.semantic", SemanticProperties.class);
    }

    @Test
    void propertiesDefaultsAndValidation() {
        // @DefaultValue solo se aplica al enlazar, no con new: por eso se usa el Binder
        SemanticProperties p = bind(Map.of());
        assertThat(p.enabled()).isTrue();
        assertThat(p.tick()).isEqualTo(Duration.ofMinutes(2));
        assertThat(p.initialDelay()).isEqualTo(Duration.ofMinutes(2));
        assertThat(p.batchSize()).isEqualTo(64);
        assertThat(p.maxPerTenantPerTick()).isEqualTo(256);
        assertThat(p.maxCandidates()).isEqualTo(2000);
        assertThat(p.minSimilarity()).isEqualTo(0.30);
        assertThat(p.limit()).isEqualTo(20);

        assertThat(bind(Map.of("app.forum.semantic.batch-size", "256")).batchSize()).isEqualTo(256);
        assertThat(bind(Map.of("app.forum.semantic.batch-size", "1")).batchSize()).isEqualTo(1);
        assertThat(bind(Map.of("app.forum.semantic.min-similarity", "0")).minSimilarity()).isZero();
        assertThat(bind(Map.of("app.forum.semantic.min-similarity", "1")).minSimilarity()).isEqualTo(1.0);
        assertThat(bind(Map.of("app.forum.semantic.limit", "50")).limit()).isEqualTo(50);

        Map<String, String> bad = Map.ofEntries(
                Map.entry("tick", "0s"), Map.entry("initial-delay", "-1s"), Map.entry("batch-size", "0"),
                Map.entry("max-per-tenant-per-tick", "0"), Map.entry("max-candidates", "0"),
                Map.entry("min-similarity", "-0.01"), Map.entry("limit", "0"));
        bad.forEach((k, v) -> assertThatThrownBy(() -> bind(Map.of("app.forum.semantic." + k, v)))
                .as(k).rootCause().hasMessageContaining("app.forum.semantic." + k));
        assertThatThrownBy(() -> bind(Map.of("app.forum.semantic.batch-size", "257"))).rootCause().hasMessageContaining("batch-size");
        assertThatThrownBy(() -> bind(Map.of("app.forum.semantic.min-similarity", "1.01"))).rootCause().hasMessageContaining("min-similarity");
        assertThatThrownBy(() -> bind(Map.of("app.forum.semantic.min-similarity", "NaN"))).rootCause().hasMessageContaining("min-similarity");
        assertThatThrownBy(() -> bind(Map.of("app.forum.semantic.limit", "51"))).rootCause().hasMessageContaining("limit");

        // fuera de rango ⇒ el contexto no arranca; application.yml enlaza los valores por defecto
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PropsConfig.class);
        runner.withPropertyValues("app.forum.semantic.batch-size=300").run(ctx -> assertThat(ctx).hasFailed());
        runner.run(ctx -> {
            SemanticProperties y = ctx.getBean(SemanticProperties.class);
            assertThat(y.batchSize()).isEqualTo(64);
            assertThat(y.tick()).isEqualTo(Duration.ofMinutes(2));
            assertThat(ctx.getEnvironment().containsProperty("app.forum.semantic.batch-size")).isTrue();
        });
    }
}
