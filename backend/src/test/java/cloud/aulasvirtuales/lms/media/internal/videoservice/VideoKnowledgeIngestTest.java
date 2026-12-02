package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.VideoKnowledgeReady;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaVideoRepository;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Ingesta del conocimiento del vídeo (spec VIDEO_SERVICE §3.9) contra FakeVideoService: artefactos sintéticos de 3 capítulos y 12 chunks. */
@RecordApplicationEvents
class VideoKnowledgeIngestTest extends AbstractIntegrationTest {

    static final String SAMPLE_ID = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";

    @Autowired VideoKnowledgeJobs jobs;
    @Autowired VideoKnowledgeIngest ingest;
    @Autowired VideoKnowledgeStore knowledge;
    @Autowired VideoChunkStore chunkStore;
    @Autowired VideoServiceConfigProvider config;
    @Autowired VideoServiceProperties props;
    @Autowired MediaVideoRepository repo;
    @Autowired Videos videos;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager txManager;
    @Autowired ApplicationEventPublisher publisher;
    @Autowired ApplicationEvents events;

    final FakeVideoService fake = FakeVideoService.get();
    final List<UUID> tenants = new ArrayList<>();
    UUID rootId;
    UUID tenant;

    @BeforeEach
    void setUp() {
        fake.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        tenant = newTenant("vki");
    }

    /** Las filas VIDEO_SERVICE bloquean el cambio de proyecto de la consola (guarda global): no se dejan (la cascada se lleva conocimiento y chunks). */
    @AfterEach
    void tearDown() {
        for (UUID id : tenants) tenantRun(id, jdbc -> jdbc.update("DELETE FROM media_video WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE'", id));
        tenants.clear();
        VideoServiceTestSettings.clear(settings, rootId);
    }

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

    void tenantRun(UUID id, java.util.function.Consumer<JdbcTemplate> work) {
        tenantSql(id, jdbc -> {
            work.accept(jdbc);
            return null;
        });
    }

    /** Vídeo READY del servicio con el análisis {@code ready} de {@code arev}, en la BD y en el fake. Devuelve [id local, id del servicio]. */
    Seeded seed(UUID tenantId, int arev) {
        UUID id = UUID.randomUUID();
        String external = fake.register(id.toString(), tenantId.toString());
        fake.setAnalysis(external, "ready", arev);
        tenantRun(tenantId, jdbc -> {
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, encode_progress, declared_size_bytes,
                                            analysis_status, analysis_arev)
                    VALUES (?, ?, 'VIDEO_SERVICE', ?, 'Clase', 'READY', 100, 1000, 'ready', ?)""", id, tenantId, external, arev);
        });
        return new Seeded(id, external);
    }

    record Seeded(UUID id, String external) { }

    static String resource(String name) {
        try (InputStream in = VideoKnowledgeIngestTest.class.getResourceAsStream("/videoservice/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String knowledgeJson(String external, int arev) {
        return resource("knowledge.sample.json").replace(SAMPLE_ID, external).replace("\"arev\": 1", "\"arev\": " + arev);
    }

    static String chunksJsonl(String external, int arev) {
        return resource("chunks.sample.jsonl").replace(SAMPLE_ID, external).replace(":a1:", ":a" + arev + ":").replace("\"arev\": 1", "\"arev\": " + arev);
    }

    static final String MARKDOWN = resource("knowledge.sample.md");

    void publish(Seeded s, int arev) { fake.setKnowledge(s.external(), arev, knowledgeJson(s.external(), arev), chunksJsonl(s.external(), arev), MARKDOWN); }

    void tick(UUID tenantId) { TenantContext.runAs(tenantId, jobs::tick); }

    void tick(UUID tenantId, VideoKnowledgeJobs j) { TenantContext.runAs(tenantId, j::tick); }

    MediaVideo row(UUID tenantId, UUID id) { return TenantContext.runAs(tenantId, () -> new TransactionTemplate(txManager).execute(s -> repo.findById(id).orElseThrow())); }

    int chunks(UUID tenantId, UUID videoId, Integer arev) {
        return tenantSql(tenantId, jdbc -> arev == null
                ? jdbc.queryForObject("SELECT count(*) FROM media_video_chunk WHERE video_id = ?", Integer.class, videoId)
                : jdbc.queryForObject("SELECT count(*) FROM media_video_chunk WHERE video_id = ? AND arev = ?", Integer.class, videoId, arev));
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    String analysisPath(Seeded s) { return "/v1/videos/" + s.external() + "/analysis"; }

    static com.kiwikoders.video.VideoServiceException sdk(int status, String code) {
        return new com.kiwikoders.video.VideoServiceException(status, code, "mensaje del SDK");
    }

    @Test
    void transientFailuresAreNetworkTimeoutInterruption5xxAnd429() {
        for (var t : new Object[][] {{0, "NETWORK_ERROR"}, {0, "TIMEOUT"}, {0, "INTERRUPTED"}, {500, "INTERNAL"}, {503, "HTTP_503"}, {429, "RATE_LIMITED"},
                {503, "ARTIFACT_HTTP_503"}, {429, "ARTIFACT_HTTP_429"}}) {
            assertThat(sdk((Integer) t[0], (String) t[1]).isTransient()).as("%s %s", t[0], t[1]).isTrue();
        }
        for (var t : new Object[][] {{0, "ARTIFACT_URL_INVALID"}, {0, "ARTIFACT_URL_REJECTED"}, {0, "ARTIFACT_TOO_LARGE"}, {0, "RESPONSE_TOO_LARGE"},
                {0, "CONFIG_INVALID"}, {0, "INVALID_RESPONSE"}, {400, "HTTP_400"}, {404, "NOT_FOUND"}, {409, "CONFLICT"}, {404, "ARTIFACT_HTTP_404"}}) {
            assertThat(sdk((Integer) t[0], (String) t[1]).isTransient()).as("%s %s", t[0], t[1]).isFalse();
        }
    }

    /** El mensaje del SDK en NETWORK_ERROR incluye el de la IOException (puede llevar el host): «Probar conexión» nunca lo muestra. */
    @Test
    void connectionTestDescriptionNeverLeaksTheSdkMessage() {
        var network = new com.kiwikoders.video.VideoServiceException(0, "NETWORK_ERROR",
                "No se pudo conectar con el servicio de vídeo: java.net.ConnectException: video-api.interno.example:8443");
        assertThat(VideoServiceConnectionTester.describe(network)).isEqualTo("Sin conexión con el servicio de vídeo").doesNotContain("interno");
        assertThat(VideoServiceConnectionTester.describe(sdk(0, "TIMEOUT"))).isEqualTo("Tiempo de espera agotado con el servicio de vídeo");
        assertThat(VideoServiceConnectionTester.describe(sdk(401, "UNAUTHORIZED"))).contains("clave API").doesNotContain("mensaje del SDK");
        assertThat(VideoServiceConnectionTester.describe(sdk(502, "HTTP_502"))).isEqualTo("El servicio de vídeo respondió HTTP 502");
        assertThat(VideoServiceConnectionTester.describe(sdk(0, "ARTIFACT_URL_INVALID"))).doesNotContain("mensaje del SDK");
    }

    @Test
    void ingestsKnowledgeAndChunks() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);

        tick(tenant);

        KnowledgeDoc doc = TenantContext.runAs(tenant, () -> knowledge.find(s.id())).orElseThrow();
        assertThat(doc.arev()).isEqualTo(1);
        assertThat(doc.videoId()).isEqualTo(s.external());
        assertThat(doc.analysisId()).isEqualTo("van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W");
        assertThat(doc.outputLanguage()).isEqualTo("es");
        assertThat(doc.durationSec()).isEqualTo(600.5);
        assertThat(doc.chapters().size()).isEqualTo(3);
        assertThat(doc.summary().path("oneLine").asString()).isEqualTo("Clase sintética sobre fracciones equivalentes.");
        assertThat(doc.transcript().path("segments").size()).isEqualTo(2);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
        assertThat(TenantContext.runAs(tenant, () -> knowledge.markdown(s.id()))).contains(MARKDOWN);

        assertThat(chunks(tenant, s.id(), 1)).isEqualTo(12);
        Map<String, Object> c1 = tenantSql(tenant, jdbc -> jdbc.queryForMap(
                "SELECT tenant_id, kind, chapter, start_sec, end_sec, text, lang, text_hash FROM media_video_chunk WHERE video_id = ? AND chunk_id = ?",
                s.id(), s.external() + ":a1:c0005"));
        assertThat(c1.get("tenant_id")).isEqualTo(tenant);
        assertThat(c1.get("kind")).isEqualTo("transcript");
        assertThat(c1.get("chapter")).isEqualTo(1);
        assertThat(((java.math.BigDecimal) c1.get("end_sec")).doubleValue()).isEqualTo(60.0);
        assertThat(c1.get("lang")).isEqualTo("es");
        assertThat((byte[]) c1.get("text_hash")).isEqualTo(sha256((String) c1.get("text")));
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isZero();
        assertThat(events.stream(VideoKnowledgeReady.class)).containsExactly(new VideoKnowledgeReady(s.id(), tenant, 1));

        // ya ingerido: la siguiente pasada no vuelve a preguntar
        long gets = fake.count("GET", analysisPath(s));
        tick(tenant);
        assertThat(fake.count("GET", analysisPath(s))).isEqualTo(gets);
        // las URLs prefirmadas nunca se guardan
        assertThat(this.<Integer>tenantSql(tenant, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM media_video_knowledge WHERE video_id = ? AND (markdown LIKE '%X-Amz%' OR inputs::text LIKE '%X-Amz%')",
                Integer.class, s.id()))).isZero();
    }

    @Test
    void rejectsKnowledgeOfOtherVideoOrArev() {
        Seeded s = seed(tenant, 1);
        fake.setKnowledge(s.external(), 1, knowledgeJson("vid_01J9ZX4Y7Q8R2K5M3N6P0T1ZZZ", 1), chunksJsonl(s.external(), 1), MARKDOWN);
        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        assertThat(chunks(tenant, s.id(), null)).isZero();
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(1);

        fake.setKnowledge(s.external(), 1, knowledgeJson(s.external(), 2), chunksJsonl(s.external(), 1), MARKDOWN);
        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        assertThat(chunks(tenant, s.id(), null)).isZero();
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(2);

        String schema2 = knowledgeJson(s.external(), 1).replace("\"schemaVersion\": 1", "\"schemaVersion\": 2");
        fake.setKnowledge(s.external(), 1, schema2, chunksJsonl(s.external(), 1), MARKDOWN);
        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(3);
        assertThat(events.stream(VideoKnowledgeReady.class)).isEmpty();
    }

    @Test
    void skipsInvalidChunkLinesAndCounts() {
        Seeded s = seed(tenant, 1);
        String x = s.external();
        String bad = String.join("\n",
                "{esto no es json",
                "{\"id\":\"vid_01J9ZX4Y7Q8R2K5M3N6P0T1ZZZ:a1:c9001\",\"videoId\":\"" + x + "\",\"arev\":1,\"kind\":\"transcript\",\"chapter\":1,\"startSec\":1,\"endSec\":2,\"text\":\"otro vídeo\",\"lang\":\"es\"}",
                "{\"id\":\"" + x + ":a2:c9002\",\"videoId\":\"" + x + "\",\"arev\":2,\"kind\":\"transcript\",\"chapter\":1,\"startSec\":1,\"endSec\":2,\"text\":\"otro arev\",\"lang\":\"es\"}",
                "{\"id\":\"" + x + ":a1:c9003\",\"videoId\":\"" + x + "\",\"arev\":1,\"kind\":\"transcript\",\"chapter\":1,\"startSec\":5,\"endSec\":5,\"text\":\"rango vacío\",\"lang\":\"es\"}",
                "{\"id\":\"" + x + ":a1:c9004\",\"videoId\":\"" + x + "\",\"arev\":1,\"kind\":\"poema\",\"chapter\":1,\"startSec\":1,\"endSec\":2,\"text\":\"tipo raro\",\"lang\":\"es\"}",
                "{\"id\":\"" + x + ":a1:c9005\",\"videoId\":\"" + x + "\",\"arev\":1,\"kind\":\"visual\",\"chapter\":\"uno\",\"startSec\":1,\"endSec\":2,\"lang\":\"es\"}",
                "[1,2,3]") + "\n";
        fake.setKnowledge(x, 1, knowledgeJson(x, 1), chunksJsonl(x, 1) + bad + "\n", MARKDOWN);

        VideoKnowledgeIngest.Fetched f = ingest.fetch(config.current(), x, 1).orElseThrow();
        assertThat(f.chunks()).hasSize(12);
        assertThat(f.invalidLines()).isEqualTo(7);

        tick(tenant);
        assertThat(chunks(tenant, s.id(), 1)).isEqualTo(12);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isZero();
    }

    @Test
    void newArevReplacesChunksAndKeepsEmbeddingsWithSameHash() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        tick(tenant);
        assertThat(chunks(tenant, s.id(), 1)).isEqualTo(12);

        // vectores de dos chunks del arev 1; en el arev 2 el texto del segundo cambia
        String kept = s.external() + ":a1:c0005";
        String changed = s.external() + ":a1:c0006";
        tenantRun(tenant, jdbc -> {
            for (String chunk : List.of(kept, changed)) {
                jdbc.update("""
                        INSERT INTO media_video_chunk_embedding (chunk_id, tenant_id, video_id, model_id, dimensions, vector, norm, text_hash)
                        SELECT id, tenant_id, video_id, 'modelo-test', 3, CAST('{0.6,0.8,0}' AS real[]), 1, text_hash
                          FROM media_video_chunk WHERE video_id = ? AND chunk_id = ?""", s.id(), chunk);
            }
        });
        String newText = "Este texto cambió en el arev 2.";
        String chunks2 = chunksJsonl(s.external(), 2).replace("El número de arriba es el numerador y el de abajo el denominador.", newText);
        fake.setKnowledge(s.external(), 2, knowledgeJson(s.external(), 2), chunks2, MARKDOWN);
        TenantContext.runAs(tenant, () -> videos.refreshFromProvider(s.id()));   // el sondeo/webhook deja analysis_arev = 2
        assertThat(row(tenant, s.id()).getAnalysisArev()).isEqualTo(2);

        tick(tenant);

        assertThat(chunks(tenant, s.id(), 1)).isZero();
        assertThat(chunks(tenant, s.id(), 2)).isEqualTo(12);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.find(s.id())).orElseThrow().arev()).isEqualTo(2);
        List<String> embedded = tenantSql(tenant, jdbc -> jdbc.queryForList("""
                SELECT c.chunk_id FROM media_video_chunk_embedding e JOIN media_video_chunk c ON c.id = e.chunk_id
                 WHERE e.video_id = ? AND e.text_hash = c.text_hash""", String.class, s.id()));
        assertThat(embedded).containsExactly(s.external() + ":a2:c0005");
        assertThat(this.<Integer>tenantSql(tenant, jdbc -> jdbc.queryForObject("SELECT count(*) FROM media_video_chunk_embedding WHERE video_id = ?",
                Integer.class, s.id()))).isEqualTo(1);
        assertThat(events.stream(VideoKnowledgeReady.class)).containsExactly(new VideoKnowledgeReady(s.id(), tenant, 1),
                new VideoKnowledgeReady(s.id(), tenant, 2));
    }

    @Test
    void sameArevReingestKeepsEmbeddingsWithSameHash() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        tick(tenant);
        tenantRun(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO media_video_chunk_embedding (chunk_id, tenant_id, video_id, model_id, dimensions, vector, norm, text_hash)
                    SELECT id, tenant_id, video_id, 'modelo-test', 3, CAST('{0.6,0.8,0}' AS real[]), 1, text_hash
                      FROM media_video_chunk WHERE video_id = ? AND chunk_id = ?""", s.id(), s.external() + ":a1:c0001");
            jdbc.update("DELETE FROM media_video_knowledge WHERE video_id = ?", s.id());   // se vuelve a ingerir el mismo arev
        });
        tick(tenant);
        assertThat(chunks(tenant, s.id(), 1)).isEqualTo(12);
        assertThat(this.<Integer>tenantSql(tenant, jdbc -> jdbc.queryForObject("SELECT count(*) FROM media_video_chunk_embedding WHERE video_id = ?",
                Integer.class, s.id()))).isEqualTo(1);
    }

    @Test
    void tooLargeArtifactIsRejectedAsDefinitiveWithoutLeaks() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        VideoServiceProperties small = withCaps(100, props.knowledge().maxChunksBytes(), props.knowledge().maxMarkdownBytes());
        VideoServiceClients clients = new VideoServiceClients(small);
        try {
            VideoKnowledgeIngest smallIngest = new VideoKnowledgeIngest(clients, small, mapper);
            assertThatThrownBy(() -> smallIngest.fetch(config.current(), s.external(), 1))
                    .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                        assertThat(e.transientFailure()).isFalse();
                        assertThat(e.getMessage()).isEqualTo("knowledge.json: 0 ARTIFACT_TOO_LARGE");
                    });
            VideoKnowledgeJobs smallJobs = new VideoKnowledgeJobs(config, smallIngest, knowledge, chunkStore, repo, txManager, publisher, dataSource);
            tick(tenant, smallJobs);
        } finally {
            clients.close();
        }
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        assertThat(chunks(tenant, s.id(), null)).isZero();
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(1);
    }

    VideoServiceProperties withCaps(long knowledgeMax, long chunksMax, long markdownMax) {
        return new VideoServiceProperties(props.webhookBaseUrl(), props.connectTimeout(), props.requestTimeout(), props.playbackTtl(),
                new VideoServiceProperties.Knowledge(knowledgeMax, chunksMax, markdownMax, Duration.ofSeconds(5)), props.index(), props.posterValidity());
    }

    /** Cada artefacto lleva su propio tope: el Markdown de más de su tope falla aunque el resto quepa. */
    @Test
    void eachArtifactUsesItsOwnCap() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        VideoServiceProperties small = withCaps(props.knowledge().maxKnowledgeBytes(), props.knowledge().maxChunksBytes(), 10);
        VideoServiceClients clients = new VideoServiceClients(small);
        try {
            assertThatThrownBy(() -> new VideoKnowledgeIngest(clients, small, mapper).fetch(config.current(), s.external(), 1))
                    .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                        assertThat(e.transientFailure()).isFalse();
                        assertThat(e.getMessage()).isEqualTo("knowledge.md: 0 ARTIFACT_TOO_LARGE");
                    });
        } finally {
            clients.close();
        }
    }

    /** Artefactos en un origen que ni es el de la API ni el de la entrega (http o IP privada): el SDK los rechaza y es definitivo. */
    @Test
    void untrustedArtifactOriginIsRejectedAsDefinitive() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        for (String origin : List.of("http://localhost:" + java.net.URI.create(fake.baseUrl()).getPort(), "https://10.0.0.5", "http://203.0.113.9")) {
            fake.artifactOrigin(origin);
            assertThatThrownBy(() -> ingest.fetch(config.current(), s.external(), 1))
                    .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                        assertThat(e.transientFailure()).isFalse();
                        assertThat(e.getMessage()).isEqualTo("knowledge.json: 0 ARTIFACT_URL_REJECTED")
                                .doesNotContain("localhost").doesNotContain("10.0.0.5").doesNotContain("X-Amz").doesNotContain("/artifacts/");
                    });
        }
        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(1);
    }

    /** Entrega en otro origen que la API: sus artefactos solo se aceptan porque el origen de la entrega configurada es de confianza. */
    @Test
    void artifactsOnTheConfiguredDeliveryOriginAreTrustedAndOnlyThatOne() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        int port = java.net.URI.create(fake.baseUrl()).getPort();
        fake.artifactOrigin("http://localhost:" + port);   // http y distinto del origen de la API (127.0.0.1)
        VideoServiceConfig api = config.current();
        VideoServiceConfig trusted = withDelivery(api, "http://localhost:" + port + "/delivery");
        VideoServiceConfig other = withDelivery(api, "http://localhost:" + (port + 1) + "/delivery");

        assertThat(ingest.fetch(trusted, s.external(), 1)).isPresent();
        for (VideoServiceConfig c : List.of(api, other)) {
            assertThatThrownBy(() -> ingest.fetch(c, s.external(), 1))
                    .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                        assertThat(e.transientFailure()).isFalse();
                        assertThat(e.getMessage()).isEqualTo("knowledge.json: 0 ARTIFACT_URL_REJECTED");
                    });
        }
    }

    static VideoServiceConfig withDelivery(VideoServiceConfig c, String delivery) {
        return new VideoServiceConfig(c.apiBaseUrl(), delivery, c.projectId(), c.apiKey(), c.playbackSecret(), c.webhookSecret(), c.profile(),
                c.analysis(), c.analysisLanguage());
    }

    @Test
    void analysisWithoutRequiredArtifactIsDefinitive() {
        Seeded s = seed(tenant, 1);
        fake.setKnowledge(s.external(), 1, knowledgeJson(s.external(), 1), null, null);   // sin chunks.jsonl
        assertThatThrownBy(() -> ingest.fetch(config.current(), s.external(), 1))
                .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> assertThat(e.transientFailure()).isFalse());
    }

    @Test
    void markdownIsOptional() {
        Seeded s = seed(tenant, 1);
        fake.setKnowledge(s.external(), 1, knowledgeJson(s.external(), 1), chunksJsonl(s.external(), 1), null);
        VideoKnowledgeIngest.Fetched f = ingest.fetch(config.current(), s.external(), 1).orElseThrow();
        assertThat(f.markdown()).isNull();
        assertThat(f.chunks()).hasSize(12);
    }

    /** Un artefacto vacío (200 sin cuerpo) llega como bytes vacíos a la validación propia, no como INVALID_RESPONSE del transporte. */
    @Test
    void emptyKnowledgeArtifactFailsValidationNotTransport() {
        Seeded s = seed(tenant, 1);
        fake.setKnowledge(s.external(), 1, "", chunksJsonl(s.external(), 1), MARKDOWN);
        assertThatThrownBy(() -> ingest.fetch(config.current(), s.external(), 1))
                .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("knowledge.json no es un objeto").doesNotContain("INVALID_RESPONSE");
                    assertThat(e.transientFailure()).isFalse();
                });
    }

    /** Un artefacto más lento que {@code knowledge.download-timeout}: TIMEOUT transitorio, no cuenta como fallo de ingesta. */
    @Test
    void slowArtifactIsATransientTimeoutThatDoesNotCountAsFailure() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        VideoServiceProperties slow = new VideoServiceProperties(null, null, null, null,
                new VideoServiceProperties.Knowledge(0, 0, 0, Duration.ofMillis(300)), null, null);
        VideoServiceClients slowClients = new VideoServiceClients(slow);
        try {
            VideoKnowledgeIngest slowIngest = new VideoKnowledgeIngest(slowClients, slow, mapper);
            fake.artifactDelay(1500);
            assertThatThrownBy(() -> slowIngest.fetch(config.current(), s.external(), 1))
                    .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                        assertThat(e.getMessage()).isEqualTo("knowledge.json: 0 TIMEOUT");
                        assertThat(e.transientFailure()).isTrue();
                    });
        } finally {
            slowClients.close();
            fake.artifactDelay(0);
        }
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isZero();
    }

    /** Un 404 del almacén de artefactos es definitivo (ARTIFACT_HTTP_404) y sí cuenta como fallo de ingesta. */
    @Test
    void artifactHttp404IsDefinitiveAndCounts() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        fake.failWith("GET", "/artifacts/" + s.external() + "/knowledge.json", 404, "NOT_FOUND");
        assertThatThrownBy(() -> ingest.fetch(config.current(), s.external(), 1))
                .isInstanceOfSatisfying(VideoKnowledgeIngest.IngestException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("knowledge.json: 404 ARTIFACT_HTTP_404");
                    assertThat(e.transientFailure()).isFalse();
                });
        tick(tenant);
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(1);
    }

    @Test
    void tenFailuresMarkIngestFailedAndRefreshKeepsIt() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        fake.failWith("GET", analysisPath(s), 403, "FORBIDDEN");   // un 4xx sí cuenta (R14)
        for (int i = 1; i <= 10; i++) {
            tick(tenant);
            assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(i);
        }
        MediaVideo v = row(tenant, s.id());
        assertThat(v.getAnalysisStatus()).isEqualTo("failed");
        assertThat(v.getAnalysisError()).isEqualTo(MediaVideo.INGEST_FAILED);
        // fuera de la selección: no se vuelve a preguntar
        tick(tenant);
        assertThat(fake.count("GET", analysisPath(s))).isEqualTo(10);

        fake.clearFailures();
        TenantContext.runAs(tenant, () -> videos.refreshFromProvider(s.id()));   // mismo arev en la API: se respeta el INGEST_FAILED
        v = row(tenant, s.id());
        assertThat(v.getAnalysisStatus()).isEqualTo("failed");
        assertThat(v.getAnalysisError()).isEqualTo(MediaVideo.INGEST_FAILED);
        assertThat(v.getAnalysisIngestFailures()).isEqualTo(10);

        publish(s, 2);                        // reanálisis: arev nuevo
        TenantContext.runAs(tenant, () -> videos.refreshFromProvider(s.id()));
        v = row(tenant, s.id());
        assertThat(v.getAnalysisStatus()).isEqualTo("ready");
        assertThat(v.getAnalysisArev()).isEqualTo(2);
        assertThat(v.getAnalysisError()).isNull();
        assertThat(v.getAnalysisIngestFailures()).isZero();

        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.find(s.id())).orElseThrow().arev()).isEqualTo(2);
    }

    @Test
    void transientFailuresNeverCountTowardsIngestFailed() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        String chunksPath = "/artifacts/" + s.external() + "/chunks.jsonl";
        for (int i = 0; i < 12; i++) {
            fake.clearFailures();
            switch (i % 4) {
                case 0 -> fake.failWith("GET", analysisPath(s), 503, "UNAVAILABLE");
                case 1 -> fake.failWith("GET", analysisPath(s), 429, "RATE_LIMITED");
                case 2 -> fake.failWith("GET", chunksPath, 502, "BAD_GATEWAY");
                default -> fake.failWith("GET", "/artifacts/" + s.external() + "/knowledge.json", 503, "UNAVAILABLE");   // el almacén de artefactos, no la API
            }
            tick(tenant);
        }
        MediaVideo v = row(tenant, s.id());
        assertThat(v.getAnalysisIngestFailures()).isZero();
        assertThat(v.getAnalysisStatus()).isEqualTo("ready");
        assertThat(v.getAnalysisError()).isNull();
        assertThat(fake.count("GET", analysisPath(s))).isEqualTo(12);   // se reintentó en cada pasada

        fake.clearFailures();
        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
    }

    /** A project suspended or with its video service turned off in ComputeHub waits: no failure is counted, and ingest resumes after. */
    @Test
    void hubBlocksNeverCountTowardsIngestFailed() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        for (int i = 0; i < 12; i++) {
            fake.clearFailures();
            fake.failWith("GET", analysisPath(s), i % 2 == 0 ? 403 : 402, i % 2 == 0 ? "SERVICE_DISABLED" : "TENANT_SUSPENDED");
            tick(tenant);
        }
        MediaVideo v = row(tenant, s.id());
        assertThat(v.getAnalysisIngestFailures()).isZero();
        assertThat(v.getAnalysisStatus()).isEqualTo("ready");
        assertThat(v.getAnalysisError()).isNull();

        fake.clearFailures();
        tick(tenant);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
    }

    @Test
    void validationFailuresDoCountTowardsIngestFailed() {
        Seeded s = seed(tenant, 1);
        fake.setKnowledge(s.external(), 1, "{no es json", chunksJsonl(s.external(), 1), MARKDOWN);
        for (int i = 1; i <= 10; i++) tick(tenant);
        MediaVideo v = row(tenant, s.id());
        assertThat(v.getAnalysisIngestFailures()).isEqualTo(10);
        assertThat(v.getAnalysisError()).isEqualTo(MediaVideo.INGEST_FAILED);
    }

    @Test
    void allCorruptChunksFailAndKeepThePreviousArev() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        tick(tenant);
        tenantRun(tenant, jdbc -> jdbc.update("""
                INSERT INTO media_video_chunk_embedding (chunk_id, tenant_id, video_id, model_id, dimensions, vector, norm, text_hash)
                SELECT id, tenant_id, video_id, 'modelo-test', 3, CAST('{0.6,0.8,0}' AS real[]), 1, text_hash
                  FROM media_video_chunk WHERE video_id = ? AND chunk_id = ?""", s.id(), s.external() + ":a1:c0001"));

        fake.setKnowledge(s.external(), 2, knowledgeJson(s.external(), 2), "{roto\n[1]\n{\"id\":\"x\"}\n", MARKDOWN);
        TenantContext.runAs(tenant, () -> videos.refreshFromProvider(s.id()));
        tick(tenant);

        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(1);
        assertThat(chunks(tenant, s.id(), 1)).isEqualTo(12);
        assertThat(chunks(tenant, s.id(), 2)).isZero();
        assertThat(this.<Integer>tenantSql(tenant, jdbc -> jdbc.queryForObject("SELECT count(*) FROM media_video_chunk_embedding WHERE video_id = ?",
                Integer.class, s.id()))).isEqualTo(1);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.find(s.id())).orElseThrow().arev()).isEqualTo(1);
    }

    @Test
    void notReadyOrUnknownAnalysisIsSkippedWithoutCountingAFailure() {
        Seeded s = seed(tenant, 1);
        fake.failWith("GET", analysisPath(s), 409, "ANALYSIS_NOT_READY");
        tick(tenant);
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isZero();
        fake.clearFailures();
        fake.setAnalysis(s.external(), null, null);   // 404
        tick(tenant);
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isZero();
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
    }

    @Test
    void successResetsFailureCounter() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        fake.failWith("GET", "/artifacts/" + s.external() + "/chunks.jsonl", 404, "NOT_FOUND");
        tick(tenant);
        tick(tenant);
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isEqualTo(2);
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();

        fake.clearFailures();
        tick(tenant);
        assertThat(row(tenant, s.id()).getAnalysisIngestFailures()).isZero();
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
        assertThat(chunks(tenant, s.id(), 1)).isEqualTo(12);
    }

    @Test
    void rlsBlocksCrossTenantRead() {
        Seeded s = seed(tenant, 1);
        publish(s, 1);
        UUID other = newTenant("vkx");
        tick(other);                                     // la otra institución no ve el vídeo: no lo ingiere
        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        tick(tenant);

        assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
        assertThat(TenantContext.runAs(other, () -> knowledge.hasKnowledge(s.id()))).isFalse();
        assertThat(TenantContext.runAs(other, () -> knowledge.find(s.id()))).isEmpty();
        assertThat(TenantContext.runAs(other, () -> knowledge.markdown(s.id()))).isEmpty();
        assertThat(chunks(other, s.id(), null)).isZero();
        assertThat(chunks(tenant, s.id(), null)).isEqualTo(12);
        assertThat(this.<Integer>tenantSql(other, jdbc -> jdbc.queryForObject("SELECT count(*) FROM media_video_knowledge WHERE video_id = ?", Integer.class, s.id())))
                .isZero();
    }
}
