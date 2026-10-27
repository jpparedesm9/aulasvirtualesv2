package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiStatus;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.VideoChunkMatch;
import cloud.aulasvirtuales.lms.material.VideoKnowledgeSummary;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoChunkIndexJobs;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Búsqueda por significado en los vídeos del curso (spec VIDEO_SERVICE §3.9). Proveedor de embeddings falso y determinista como el de
 * {@code ForumSemanticSearchFlowTest}: cada texto es un vector de {@link #CONCEPTS} (1 si contiene la palabra) más un sesgo fijo, y falla
 * si se le llama con una transacción abierta. Los chunks se siembran con SQL de la aplicación (RLS) y se indexan ejecutando el job real.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoSearchFlowTest extends VideoServiceFlowSupport {

    static final List<String> CONCEPTS = List.of("fotosintesis", "planta", "algebra", "matriz", "historia", "guerra", "musica");
    static final AtomicInteger IPS = new AtomicInteger();

    @MockitoBean AiGateway ai;
    @Autowired VideoChunkIndexJobs indexJobs;
    @Autowired Materials materials;
    /** Espía del real: solo la prueba del plan cambia {@code current()} (Spring lo restablece tras cada prueba). */
    @MockitoSpyBean Entitlements entitlements;

    volatile boolean embeddingOn;
    final List<List<String>> calls = new CopyOnWriteArrayList<>();
    final List<Boolean> inTx = new CopyOnWriteArrayList<>();

    @BeforeEach
    void fakeProvider() {
        embeddingOn = true;
        when(ai.status()).thenAnswer(inv -> new AiStatus(false, false, embeddingOn));
        when(ai.embed(any())).thenAnswer(inv -> fake(inv.getArgument(0)));
    }

    EmbeddingResponse fake(EmbeddingRequest req) {
        boolean active = TransactionSynchronizationManager.isActualTransactionActive();
        inTx.add(active);
        calls.add(req.texts());
        if (active) throw new IllegalStateException("embed dentro de una transacción");   // como el gateway real
        List<float[]> out = new ArrayList<>();
        for (String text : req.texts()) out.add(vector(text));
        return new EmbeddingResponse(out, "modelo-a", 8, 0);
    }

    static float[] vector(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        float[] v = new float[8];
        for (int i = 0; i < CONCEPTS.size(); i++) v[i] = lower.contains(CONCEPTS.get(i)) ? 1f : 0f;
        v[7] = 0.1f;
        return v;
    }

    // ---------------------------------------------------------------- utilidades

    String search() { return "/api/tenant/courses/" + courseId + "/videos/search"; }

    /** Cada búsqueda desde una IP propia (salvo que se fije): el límite por IP no se mezcla entre pruebas. */
    MvcTestResult searchAs(String host, String token, String q, String limit, String ip) {
        var req = mvc.get().uri(search()).header("Host", host).header("Authorization", "Bearer " + token)
                .header("X-Forwarded-For", ip == null ? "198.18." + (IPS.get() / 250) + "." + (IPS.incrementAndGet() % 250 + 1) : ip);
        if (q != null) req = req.param("q", q);
        if (limit != null) req = req.param("limit", limit);
        return req.exchange();
    }

    MvcTestResult search(String token, String q) { return searchAs(t.host(), token, q, null, null); }

    /** Ítem VIDEO_SERVICE READY cuyos chunks son {@code texts} (arev 1, 10 s cada uno, capítulo 1). */
    String itemWithChunks(String sectionId, String... texts) {
        String item = serviceVideoItem(sectionId, "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 120.0, 100L);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        UUID video = UUID.fromString(itemVideo(item, "videoId").toString());
        tenantSql(jdbc -> {
            for (int i = 0; i < texts.length; i++) {
                jdbc.update("""
                        INSERT INTO media_video_chunk(id, tenant_id, video_id, arev, chunk_id, kind, chapter, start_sec, end_sec, text, lang, text_hash)
                        VALUES (?, ?, ?, 1, ?, 'transcript', 1, ?, ?, ?, 'es', sha256(convert_to(?, 'UTF8')))""",
                        UUID.randomUUID(), t.tenantId(), video, vid + ":a1:c" + i, i * 10.5, i * 10.5 + 10, texts[i], texts[i]);
            }
        });
        return item;
    }

    void index() { TenantContext.runAs(t.tenantId(), () -> indexJobs.tick()); }

    void rename(String itemId, String title) {
        assertThat(api.patch(teacher, "/api/tenant/items/" + itemId, "{\"title\":\"%s\"}".formatted(title))).hasStatusOk();
    }

    record Fixture(String visible, String draft, String inHiddenSection) { }

    /** Tres ítems con chunks de fotosíntesis: uno publicado en sección publicada, uno en borrador y uno en una sección sin publicar. */
    Fixture fixture() {
        String open = section("Publicada");
        String closed = section("Oculta");
        String visible = itemWithChunks(open, "La fotosintesis de la planta", "La planta crece");
        String draft = itemWithChunks(open, "Borrador sobre fotosintesis");
        String inHidden = itemWithChunks(closed, "Sección oculta: fotosintesis");
        rename(visible, "Clase visible");
        publishSection(open);
        publishItem(visible);
        publishItem(inHidden);
        index();
        calls.clear();
        inTx.clear();
        return new Fixture(visible, draft, inHidden);
    }

    // ---------------------------------------------------------------- pruebas

    @Test
    void searchReturnsVisibleItemsOnly() {
        Fixture f = fixture();

        var r = search(student, "fotosintesis");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$[*].itemId")).as("solo el ítem visible para la alumna").containsOnly(f.visible());
        assertThat(TenantApi.<String>json(r, "$[0].itemTitle")).isEqualTo("Clase visible");
        assertThat(TenantApi.<String>json(r, "$[0].snippet")).isEqualTo("La fotosintesis de la planta");
        assertThat(TenantApi.<String>json(r, "$[0].kind")).isEqualTo("transcript");
        assertThat(TenantApi.<Integer>json(r, "$[0].chapter")).isEqualTo(1);
        assertThat(TenantApi.<Double>json(r, "$[0].startSec")).isEqualTo(0.0);
        assertThat(TenantApi.<Double>json(r, "$[0].endSec")).isEqualTo(10.0);
        assertThat(TenantApi.<String>json(r, "$[0].chunkId")).endsWith(":a1:c0");
        List<Double> scores = TenantApi.json(r, "$[*].score");
        assertThat(scores).isSortedAccordingTo((a, b) -> Double.compare(b, a));
        assertThat(scores.getFirst()).as("coseno de [1,0,…,0.1] con [1,1,0,…,0.1]").isEqualTo(0.709);
        assertThat(inTx).as("el embed de la consulta sale fuera de toda transacción").containsExactly(false);
        assertThat(calls).containsExactly(List.of("fotosintesis"));

        var editor = search(teacher, "fotosintesis");
        assertThat(editor).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(editor, "$[*].itemId")).as("los editores buscan también en borradores")
                .contains(f.visible(), f.draft(), f.inHiddenSection());
    }

    @Test
    void searchHonoursLimitAndValidatesInput() {
        fixture();
        var r = searchAs(t.host(), teacher, "planta", "1", null);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(r, "$")).hasSize(1);
        assertThat(search(teacher, null)).hasStatus(422);
        assertThat(search(teacher, "   ")).hasStatus(422);
        assertThat(search(teacher, "x".repeat(201))).hasStatus(422);
        assertThat(searchAs(t.host(), teacher, "planta", "0", null)).hasStatus(422);
        assertThat(searchAs(t.host(), teacher, "planta", "21", null)).hasStatus(422);
        assertThat(search(outsider, "planta").getResponse().getStatus()).isIn(403, 404);
        assertThat(calls).as("la validación y el acceso se deciden antes de gastar embeddings").hasSize(1);
    }

    @Test
    void search503WithoutEmbeddings() {
        String open = section("Publicada");
        String item = itemWithChunks(open, "La fotosintesis de la planta");
        publishSection(open);
        publishItem(item);

        var notIndexed = search(student, "fotosintesis");
        assertThat(notIndexed).hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_SEARCH_NOT_READY");

        index();
        embeddingOn = false;
        calls.clear();
        assertThat(search(student, "fotosintesis")).hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_SEARCH_NOT_READY");
        assertThat(calls).as("con la IA de embeddings apagada no se llama al proveedor").isEmpty();

        embeddingOn = true;
        doThrow(new DomainException(ErrorCode.AI_BUSY)).when(ai).embed(any());
        assertThat(search(student, "fotosintesis")).hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_SEARCH_NOT_READY");
    }

    /** Puerta del plan (como NOT_IN_PLAN del foro): el perfil de test no aplica el plan, así que se fuerza aquí un plan sin IA. */
    @Test
    void search503WhenThePlanHasNoAi() {
        Fixture f = fixture();
        Entitlement real = TenantContext.runAs(t.tenantId(), () -> entitlements.current());
        Entitlement noAi = new Entitlement(real.planCode(), real.kind(), real.maxUsers(), real.usedUsers(), false, real.sellingEnabled(),
                real.status(), real.periodEnd(), real.cancelAtPeriodEnd());
        doReturn(noAi).when(entitlements).current();

        assertThat(search(student, "fotosintesis")).hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_SEARCH_NOT_READY");
        assertThat(calls).as("sin plan con IA no se gasta embedding").isEmpty();

        doReturn(real).when(entitlements).current();
        assertThat(TenantApi.<List<String>>json(search(student, "fotosintesis"), "$[*].itemId")).containsOnly(f.visible());
    }

    @Test
    void searchWithoutVideosIsNotReady() {
        section("Vacía");
        assertThat(search(teacher, "fotosintesis")).hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_SEARCH_NOT_READY");
        assertThat(calls).as("sin vídeos que buscar no se gasta embedding").isEmpty();
    }

    @Test
    void searchRateLimited() {
        String ip = "198.19.7.7";
        for (int i = 0; i < 30; i++) assertThat(searchAs(t.host(), teacher, null, null, ip).getResponse().getStatus()).isNotEqualTo(429);
        var limited = searchAs(t.host(), teacher, "planta", null, ip);
        assertThat(limited).hasStatus(429).bodyJson().extractingPath("$.code").isEqualTo("RATE_LIMITED");
        assertThat(limited.getResponse().getHeader("Retry-After")).isEqualTo("60");
    }

    @Test
    void facadeSearchesAndSummarisesOnlyVisibleItems() {
        Fixture f = fixture();
        UUID video = UUID.fromString(itemVideo(f.visible(), "videoId").toString());
        UUID draftVideo = UUID.fromString(itemVideo(f.draft(), "videoId").toString());
        tenantSql(jdbc -> {
            for (UUID v : List.of(video, draftVideo)) {
                jdbc.update("""
                        INSERT INTO media_video_knowledge (video_id, tenant_id, analysis_id, arev, output_language, duration_sec, summary, chapters,
                                                           concepts, highlights, questions, transcript)
                        VALUES (?, ?, 'van_1', 1, 'es', 20, CAST(? AS jsonb), CAST(? AS jsonb), '[]', '[]', '[]', '{"segments":[]}')""",
                        v, t.tenantId(), "{\"oneLine\":\"Fotosíntesis\",\"paragraph\":\"p\",\"detailed\":\"d\"}",
                        "[{\"index\":1,\"title\":\"Luz\",\"startSec\":0,\"endSec\":20}]");
            }
        });

        List<VideoKnowledgeSummary> summaries = as(studentId, () -> materials.videoKnowledge(UUID.fromString(courseId)));
        assertThat(summaries).containsExactly(new VideoKnowledgeSummary(UUID.fromString(f.visible()), "Clase visible", "Fotosíntesis",
                List.of(new VideoKnowledgeSummary.Chapter("Luz", 0))));
        assertThat(as(teacherId, () -> materials.videoKnowledge(UUID.fromString(courseId)))).hasSize(2);

        List<VideoChunkMatch> hits = as(studentId, () -> materials.searchVideoChunks(UUID.fromString(courseId), "modelo-a", vector("fotosintesis"), 50));
        assertThat(hits).extracting(VideoChunkMatch::itemId).containsOnly(UUID.fromString(f.visible()));
        assertThat(as(studentId, () -> materials.searchVideoChunks(UUID.fromString(courseId), "otro-modelo", vector("fotosintesis"), 5))).isEmpty();
    }

    <T> T as(String userId, Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(UUID.fromString(userId), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            return TenantContext.runAs(t.tenantId(), action);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void crossTenantIs404() {
        fixture();
        TestFixtures.ProvisionedTenant other = fixtures.provision("vsr");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(searchAs(other.host(), otherAdmin, "fotosintesis", null, null)).hasStatus(404);
        assertThat(calls).isEmpty();
    }
}
