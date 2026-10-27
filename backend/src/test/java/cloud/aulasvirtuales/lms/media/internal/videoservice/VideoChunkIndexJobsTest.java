package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiStatus;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Embeddings de los chunks del vídeo (spec VIDEO_SERVICE §3.9), calcado de {@code SemanticIndexJobsTest}: proveedor falso y determinista
 * (8 dimensiones derivadas del SHA-256 del texto, modelo configurable) que falla si se le llama con una transacción abierta. Lotes de 3 y
 * tope de 7 por pasada. Vídeos y chunks se siembran con la conexión de la aplicación (RLS) en instituciones propias de cada prueba.
 */
@TestPropertySource(properties = {"app.media.videoservice.index.batch-size=3", "app.media.videoservice.index.max-per-tick=7"})
class VideoChunkIndexJobsTest extends AbstractIntegrationTest {

    static final String PROBE = "sonda";

    @MockitoBean AiGateway ai;
    @Autowired VideoChunkIndexJobs jobs;
    @Autowired VideoChunkEmbeddingStore store;
    @Autowired VideoServiceProperties props;
    @Autowired PlatformTransactionManager txManager;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final List<UUID> tenants = new ArrayList<>();

    volatile String model;
    volatile int dims;
    /** Textos de cada llamada a embed que no es la sonda, en orden. */
    final List<List<String>> calls = new CopyOnWriteArrayList<>();
    final List<Boolean> txActive = new CopyOnWriteArrayList<>();
    volatile Function<String, float[]> vectors;

    @BeforeEach
    void setUp() {
        model = "modelo-a";
        dims = 8;
        vectors = null;
        jobs.probeTtl = Duration.ZERO;   // sin memoria de la sonda: los cambios de modelo entre pasadas seguidas se ven
        when(ai.status()).thenReturn(new AiStatus(false, false, true));
        when(ai.embed(any())).thenAnswer(inv -> fake(inv.getArgument(0)));
    }

    /** Las filas VIDEO_SERVICE bloquean el cambio de proyecto de la consola (guarda global): no se dejan; la cascada se lleva chunks y vectores. */
    @AfterEach
    void tearDown() {
        for (UUID id : tenants) tenantRun(id, jdbc -> jdbc.update("DELETE FROM media_video WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE'", id));
        tenants.clear();
        jobs.probeTtl = VideoChunkIndexJobs.PROBE_TTL;
    }

    EmbeddingResponse fake(EmbeddingRequest req) {
        boolean active = TransactionSynchronizationManager.isActualTransactionActive();
        txActive.add(active);
        if (active) throw new IllegalStateException("embed dentro de una transacción");   // como el gateway real
        String m = model;
        int d = dims;
        if (!req.texts().equals(List.of(PROBE))) calls.add(req.texts());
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

    // ---------------------------------------------------------------- siembra (conexión de la aplicación, RLS)

    UUID newTenant(String prefix) {
        UUID id = fixtures.provision(prefix).tenantId();
        tenants.add(id);
        return id;
    }

    <T> T tenantSql(UUID id, Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, id.toString());
            return work.apply(jdbc);
        });
    }

    void tenantRun(UUID id, Consumer<JdbcTemplate> work) {
        tenantSql(id, jdbc -> {
            work.accept(jdbc);
            return null;
        });
    }

    record Chunk(UUID id, UUID video, String text) { }

    /** Vídeo READY del servicio con un chunk por texto (arev 1, 10 s cada uno). */
    List<Chunk> video(UUID tenant, String... texts) {
        UUID video = UUID.randomUUID();
        List<Chunk> out = new ArrayList<>();
        tenantRun(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, encode_progress, declared_size_bytes,
                                            analysis_status, analysis_arev)
                    VALUES (?, ?, 'VIDEO_SERVICE', ?, 'Clase', 'READY', 100, 1000, 'ready', 1)""", video, tenant, "vid_" + video.toString().replace("-", ""));
            for (int i = 0; i < texts.length; i++) {
                UUID id = UUID.randomUUID();
                jdbc.update("""
                        INSERT INTO media_video_chunk(id, tenant_id, video_id, arev, chunk_id, kind, chapter, start_sec, end_sec, text, lang, text_hash)
                        VALUES (?, ?, ?, 1, ?, 'transcript', 1, ?, ?, ?, 'es', sha256(convert_to(?, 'UTF8')))""",
                        id, tenant, video, "vid:a1:t" + i, i * 10, i * 10 + 10, texts[i], texts[i]);
                out.add(new Chunk(id, video, texts[i]));
            }
        });
        return out;
    }

    Map<String, Object> row(UUID tenant, Chunk c) {
        List<Map<String, Object>> rows = tenantSql(tenant, jdbc -> jdbc.queryForList(
                "SELECT tenant_id, video_id, model_id, dimensions, cardinality(vector) AS n, norm, text_hash FROM media_video_chunk_embedding WHERE chunk_id = ?",
                c.id()));
        return rows.isEmpty() ? null : rows.get(0);
    }

    String modelOf(UUID tenant, Chunk c) {
        Map<String, Object> r = row(tenant, c);
        return r == null ? null : (String) r.get("model_id");
    }

    void tick(UUID tenant) { TenantContext.runAs(tenant, () -> jobs.tick()); }

    List<String> embedded() { return calls.stream().flatMap(List::stream).toList(); }

    List<Chunk> chunks(UUID tenant, int n) {
        String[] texts = new String[n];
        for (int i = 0; i < n; i++) texts[i] = "Fragmento de la transcripción número " + i;
        return video(tenant, texts);
    }

    // ---------------------------------------------------------------- pruebas

    @Test
    void embedsPendingChunksOutsideTransaction() {
        UUID t = newTenant("vci");
        List<Chunk> cs = chunks(t, 8);

        tick(t);

        assertThat(txActive).as("ni la sonda ni los lotes llaman a la IA con una transacción abierta").isNotEmpty().containsOnly(false);
        assertThat(calls.stream().map(List::size).toList()).as("lotes de 3 hasta el tope de 7 por pasada").containsExactly(3, 3, 1);
        assertThat(cs.stream().filter(c -> row(t, c) != null).count()).isEqualTo(7);
        Chunk first = cs.get(0);
        Map<String, Object> r = row(t, first);
        assertThat(r.get("tenant_id")).isEqualTo(t);
        assertThat(r.get("video_id")).isEqualTo(first.video());
        assertThat(r.get("model_id")).isEqualTo("modelo-a");
        assertThat(r.get("dimensions")).isEqualTo(8);
        assertThat(r.get("n")).isEqualTo(8);
        assertThat((byte[]) r.get("text_hash")).isEqualTo(sha(first.text()));
        float[] v = vector(first.text(), 8);
        double sum = 0;
        for (float x : v) sum += (double) x * x;
        assertThat(((Number) r.get("norm")).doubleValue()).isCloseTo(Math.sqrt(sum), org.assertj.core.data.Offset.offset(1e-5));

        calls.clear();
        tick(t);
        assertThat(embedded()).as("la siguiente pasada solo indexa lo que faltaba").hasSize(1);
        calls.clear();
        tick(t);
        assertThat(embedded()).as("idempotente: nada pendiente").isEmpty();
    }

    @Test
    void skipsWhenEmbeddingDisabled() {
        UUID t = newTenant("vcd");
        List<Chunk> cs = chunks(t, 2);

        when(ai.status()).thenReturn(new AiStatus(true, true, false));
        tick(t);
        assertThat(txActive).as("sin embeddings activos ni siquiera se sondea").isEmpty();
        assertThat(row(t, cs.get(0))).isNull();

        when(ai.status()).thenReturn(new AiStatus(false, false, true));
        VideoServiceProperties off = new VideoServiceProperties(props.webhookBaseUrl(), props.connectTimeout(), props.requestTimeout(),
                props.playbackTtl(), props.pollDelay(), props.originsSyncDelay(), props.knowledge(), new VideoServiceProperties.Index(false, 3, 7));
        VideoChunkIndexJobs disabled = new VideoChunkIndexJobs(store, ai, off, txManager);
        assertThat(disabled.enabled()).isFalse();
        TenantContext.runAs(t, () -> disabled.tick());
        assertThat(txActive).as("app.media.videoservice.index.enabled=false: no se llama a la IA").isEmpty();
        assertThat(row(t, cs.get(0))).isNull();

        assertThat(jobs.enabled()).isTrue();
    }

    @Test
    void reembedsWhenModelChanges() {
        UUID t = newTenant("vcm");
        List<Chunk> cs = chunks(t, 2);
        tick(t);
        assertThat(cs).allSatisfy(c -> assertThat(modelOf(t, c)).isEqualTo("modelo-a"));

        calls.clear();
        model = "modelo-b";   // ningún chunk nuevo: solo la sonda delata el cambio
        tick(t);
        assertThat(embedded()).containsExactlyInAnyOrder(cs.get(0).text(), cs.get(1).text());
        assertThat(cs).allSatisfy(c -> assertThat(modelOf(t, c)).isEqualTo("modelo-b"));

        calls.clear();
        model = "modelo-b";
        dims = 4;   // mismo modelo, otras dimensiones: también se reindexa
        tick(t);
        assertThat(embedded()).hasSize(2);
        assertThat(row(t, cs.get(0)).get("dimensions")).isEqualTo(4);

        // texto cambiado (hash distinto del guardado): se reindexa
        calls.clear();
        tenantRun(t, jdbc -> jdbc.update("UPDATE media_video_chunk SET text = 'Texto corregido', text_hash = sha256(convert_to('Texto corregido', 'UTF8')) WHERE id = ?",
                cs.get(0).id()));
        tick(t);
        assertThat(embedded()).containsExactly("Texto corregido");
        assertThat((byte[]) row(t, cs.get(0)).get("text_hash")).isEqualTo(sha("Texto corregido"));
    }

    @Test
    void poisonTextIsParkedAfterThreeStrikes() {
        UUID t = newTenant("vcp");
        List<Chunk> cs = video(t, "VENENO que el proveedor rechaza siempre");
        doAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            if (req.texts().stream().anyMatch(x -> x.contains("VENENO"))) {
                calls.add(req.texts());
                throw new DomainException(ErrorCode.AI_PROVIDER_ERROR);
            }
            return fake(req);
        }).when(ai).embed(any());

        for (int i = 0; i < VideoChunkIndexJobs.MAX_STRIKES; i++) {
            assertThatCode(() -> tick(t)).doesNotThrowAnyException();
        }
        assertThat(calls).as("un intento por pasada").hasSize(VideoChunkIndexJobs.MAX_STRIKES);
        assertThat(row(t, cs.get(0))).isNull();

        calls.clear();
        tick(t);
        assertThat(calls).as("apartado tras %d pasadas fallando solo", VideoChunkIndexJobs.MAX_STRIKES).isEmpty();

        // un chunk sano posterior sigue indexándose aunque el veneno esté apartado
        List<Chunk> healthy = video(t, "Fragmento sano");
        tick(t);
        assertThat(embedded()).containsExactly("Fragmento sano");
        assertThat(row(t, healthy.get(0))).isNotNull();
    }

    @Test
    void poisonInsideABatchIsSetAsideAtOnceAndTheRestIsSaved() {
        UUID t = newTenant("vcb");
        List<Chunk> cs = video(t, "Fragmento uno", "VENENO del lote", "Fragmento tres");
        doAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            if (req.texts().stream().anyMatch(x -> x.contains("VENENO"))) {
                calls.add(req.texts());
                throw new DomainException(ErrorCode.AI_PROVIDER_ERROR);
            }
            return fake(req);
        }).when(ai).embed(any());

        tick(t);
        assertThat(row(t, cs.get(0))).isNotNull();
        assertThat(row(t, cs.get(1))).isNull();
        assertThat(row(t, cs.get(2))).isNotNull();
        calls.clear();
        tick(t);
        assertThat(calls).as("el veneno quedó apartado en la primera pasada (otro texto del lote funcionó)").isEmpty();
    }

    @Test
    void blankChunkTextIsNeverEmbedded() {
        UUID t = newTenant("vcw");
        List<Chunk> cs = video(t, " \n\t ", "Fragmento con texto");

        tick(t);

        assertThat(embedded()).containsExactly("Fragmento con texto");
        assertThat(row(t, cs.get(0))).isNull();
        calls.clear();
        tick(t);
        assertThat(calls).as("el blanco no queda pendiente para siempre").isEmpty();
    }

    @Test
    void searchRanksByDotAndFiltersItems() {
        UUID t = newTenant("vcs");
        float[] a = unit(0);
        vectors = text -> text.contains("fotosíntesis") ? a
                : text.contains("célula") ? new float[]{0.6f, 0.8f, 0, 0, 0, 0, 0, 0}
                : text.contains("oculto") ? a
                : unit(1);
        List<Chunk> visible = video(t, "La célula vegetal", "Hablemos de la fotosíntesis", "Otro tema distinto");
        List<Chunk> hidden = video(t, "Vídeo oculto sobre fotosíntesis");
        tick(t);

        List<VideoChunkEmbeddingStore.Hit> hits = search(t, Set.of(visible.get(0).video()), "modelo-a", a, 10);
        assertThat(hits).extracting(VideoChunkEmbeddingStore.Hit::chunkId).containsExactly("vid:a1:t1", "vid:a1:t0", "vid:a1:t2");
        assertThat(hits).allSatisfy(h -> assertThat(h.videoId()).isEqualTo(visible.get(0).video()));
        VideoChunkEmbeddingStore.Hit top = hits.get(0);
        assertThat(top.score()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(hits.get(1).score()).isCloseTo(0.6, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(top.kind()).isEqualTo("transcript");
        assertThat(top.chapter()).isEqualTo(1);
        assertThat(top.startSec()).isEqualTo(10.0);
        assertThat(top.endSec()).isEqualTo(20.0);
        assertThat(top.snippet()).isEqualTo("Hablemos de la fotosíntesis");

        assertThat(search(t, Set.of(visible.get(0).video()), "modelo-a", a, 1)).hasSize(1);
        assertThat(search(t, Set.of(visible.get(0).video(), hidden.get(0).video()), "modelo-a", a, 10)).hasSize(4);
        assertThat(search(t, Set.of(), "modelo-a", a, 10)).as("sin vídeos visibles no hay resultados").isEmpty();
        assertThat(search(t, Set.of(visible.get(0).video()), "modelo-b", a, 10)).as("otro modelo").isEmpty();
        assertThat(search(t, Set.of(visible.get(0).video()), "modelo-a", new float[]{1, 0, 0, 0}, 10)).as("otras dimensiones").isEmpty();

        assertThat(TenantContext.<Boolean>runAs(t, () -> new TransactionTemplate(txManager).execute(s ->
                store.hasVectors(Set.of(visible.get(0).video()), "modelo-a", 8)))).isTrue();
        assertThat(TenantContext.<Boolean>runAs(t, () -> new TransactionTemplate(txManager).execute(s ->
                store.hasVectors(Set.of(visible.get(0).video()), "modelo-b", 8)))).isFalse();

        // texto largo: el extracto se corta a 300 caracteres
        List<Chunk> longOne = video(t, "fotosíntesis " + "x".repeat(400));
        tick(t);
        assertThat(search(t, Set.of(longOne.get(0).video()), "modelo-a", a, 10).get(0).snippet()).hasSize(300);
    }

    @Test
    void tenantsAreIsolatedByRls() {
        UUID ta = newTenant("vca");
        UUID tb = newTenant("vcz");
        List<Chunk> ca = video(ta, "Fragmento de la institución A");
        List<Chunk> cb = video(tb, "Fragmento de la institución B");

        tick(ta);
        assertThat(embedded()).containsExactly(ca.get(0).text());
        assertThat(row(tb, cb.get(0))).isNull();

        tick(tb);
        assertThat(row(tb, cb.get(0)).get("tenant_id")).isEqualTo(tb);

        float[] q = vector(cb.get(0).text(), 8);
        assertThat(search(ta, Set.of(cb.get(0).video()), "modelo-a", q, 10)).as("A no ve los vectores de B aunque pida su vídeo").isEmpty();
        assertThat(search(tb, Set.of(cb.get(0).video()), "modelo-a", q, 10)).hasSize(1);
        assertThat(this.<Long>tenantSql(ta, jdbc -> jdbc.queryForObject("SELECT count(*) FROM media_video_chunk_embedding WHERE chunk_id IN (?, ?)",
                Long.class, ca.get(0).id(), cb.get(0).id()))).isEqualTo(1L);
    }

    List<VideoChunkEmbeddingStore.Hit> search(UUID tenant, Set<UUID> videos, String m, float[] q, int limit) {
        return TenantContext.runAs(tenant, () -> {
            TransactionTemplate tx = new TransactionTemplate(txManager);
            tx.setReadOnly(true);
            return tx.execute(s -> store.search(videos, m, q, limit));
        });
    }

    static float[] unit(int i) {
        float[] v = new float[8];
        v[i] = 1f;
        return v;
    }
}
