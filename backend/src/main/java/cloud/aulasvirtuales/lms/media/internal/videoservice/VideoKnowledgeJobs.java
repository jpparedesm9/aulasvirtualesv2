package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoKnowledgeReady;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaVideoRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ingesta del conocimiento de los vídeos de la institución del contexto (spec VIDEO_SERVICE §3.9). Una pasada:
 * <ol>
 *   <li>Candado consultivo de sesión {@code media-knowledge:<tenant>} (si otra réplica lo tiene, no se hace nada).</li>
 *   <li>Tx corta de lectura: hasta {@value #MAX_PER_TICK} vídeos {@code VIDEO_SERVICE} con {@code analysis_status='ready'}, sin
 *       {@code INGEST_FAILED} y cuyo {@code analysis_arev} no es el del conocimiento guardado.</li>
 *   <li>Fuera de tx, {@link VideoKnowledgeIngest#fetch}: lo no listo ({@code 404}/{@code 409 ANALYSIS_NOT_READY}) se salta sin contar.</li>
 *   <li>Tx nueva de escritura bajo {@code FOR UPDATE} del vídeo (si su {@code arev} cambió entretanto, no se escribe nada): conocimiento,
 *       chunks (atómico: los de otro {@code arev} se borran solo tras escribir los nuevos) y contador de fallos a 0. Tras el commit,
 *       {@link VideoKnowledgeReady}.</li>
 * </ol>
 * Cada fallo (4xx, tope, URL rechazada, validación o escritura) suma uno a {@code analysis_ingest_failures} en una tx corta (los pasajeros
 * —red, plazo, 5xx, 429— solo aplazan el vídeo al final de la cola, ruling R14); al
 * {@value #MAX_FAILURES}.º el análisis queda {@code failed} con {@link MediaVideo#INGEST_FAILED} y sale de la selección hasta un {@code arev}
 * nuevo. Los avisos llevan el id local del vídeo y un motivo fijo: nunca URLs de artefactos ni cuerpos.
 */
@Component
public class VideoKnowledgeJobs {

    private static final Logger log = LoggerFactory.getLogger(VideoKnowledgeJobs.class);

    static final int MAX_PER_TICK = 5;
    static final int MAX_FAILURES = 10;

    /** tenant_id explícito: el predicado RLS de media_video lleva un OR (definer_lookup) y sin él no se usaría el índice por institución. */
    private static final String DUE = """
            SELECT v.id, v.external_id, v.analysis_arev
              FROM media_video v
             WHERE v.tenant_id = ? AND v.provider = 'VIDEO_SERVICE' AND v.analysis_status = 'ready' AND v.analysis_arev IS NOT NULL
               AND v.analysis_error IS DISTINCT FROM 'INGEST_FAILED'
               AND v.analysis_arev IS DISTINCT FROM (SELECT k.arev FROM media_video_knowledge k WHERE k.video_id = v.id)
             ORDER BY v.updated_at, v.id
             LIMIT ?""";

    private record Due(UUID id, String externalId, int arev) { }

    private final VideoServiceConfigProvider config;
    private final VideoKnowledgeIngest ingest;
    private final VideoKnowledgeStore knowledge;
    private final VideoChunkStore chunks;
    private final MediaVideoRepository videos;
    private final ApplicationEventPublisher events;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public VideoKnowledgeJobs(VideoServiceConfigProvider config, VideoKnowledgeIngest ingest, VideoKnowledgeStore knowledge, VideoChunkStore chunks,
                              MediaVideoRepository videos, PlatformTransactionManager txManager, ApplicationEventPublisher events,
                              DataSource dataSource) {
        this.config = config;
        this.ingest = ingest;
        this.knowledge = knowledge;
        this.chunks = chunks;
        this.videos = videos;
        this.events = events;
        this.dataSource = dataSource;
        this.jdbc = new JdbcTemplate(dataSource);
        this.read = new TransactionTemplate(txManager);
        this.read.setReadOnly(true);
        this.read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.write = new TransactionTemplate(txManager);
        this.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Una pasada para la institución del contexto; devuelve cuántos vídeos quedaron ingeridos. Idempotente. */
    public int tick() {
        VideoServiceConfig c = config.current();
        if (!c.isConfigured()) return 0;
        UUID tenant = TenantContext.require();
        Integer done = withTryLock("media-knowledge:" + tenant, () -> run(c, tenant));
        return done == null ? 0 : done;
    }

    private int run(VideoServiceConfig c, UUID tenant) {
        List<Due> due = read.execute(s -> jdbc.query(DUE, (rs, i) -> new Due(rs.getObject("id", UUID.class), rs.getString("external_id"),
                rs.getInt("analysis_arev")), tenant, MAX_PER_TICK));
        int done = 0;
        for (Due d : due == null ? List.<Due>of() : due) {
            if (ingestOne(c, tenant, d)) done++;
        }
        return done;
    }

    private boolean ingestOne(VideoServiceConfig c, UUID tenant, Due d) {
        Optional<VideoKnowledgeIngest.Fetched> fetched;
        try {
            fetched = ingest.fetch(c, d.externalId(), d.arev());   // fuera de toda transacción
        } catch (VideoKnowledgeIngest.IngestException e) {
            if (e.transientFailure()) {
                log.debug("Ingesta del conocimiento del vídeo {} aplazada por un fallo pasajero ({})", d.id(), e.getClass().getSimpleName());
                touch(d);   // R14: red, 5xx o 429 no gastan el presupuesto de fallos; al final de la cola
                return false;
            }
            failed(d, e.getMessage());
            return false;
        } catch (RuntimeException e) {
            failed(d, e.getClass().getSimpleName());
            return false;
        }
        if (fetched.isEmpty()) {
            touch(d);   // aún no listo: al final de la cola, sin contar un fallo
            return false;
        }
        VideoKnowledgeIngest.Fetched f = fetched.get();
        Boolean saved;
        try {
            saved = write.execute(s -> save(tenant, d, f));
        } catch (RuntimeException e) {
            failed(d, "escritura fallida (" + e.getClass().getSimpleName() + ")");
            return false;
        }
        if (!Boolean.TRUE.equals(saved)) return false;
        int lines = f.invalidLines() + f.chunks().size();
        if (f.invalidLines() * 5 > lines) {
            log.warn("Conocimiento del vídeo {} (arev {}): {} de {} líneas de chunks descartadas", d.id(), d.arev(), f.invalidLines(), lines);
        } else if (f.invalidLines() > 0) {
            log.info("Conocimiento del vídeo {} (arev {}): {} de {} líneas de chunks descartadas", d.id(), d.arev(), f.invalidLines(), lines);
        }
        events.publishEvent(new VideoKnowledgeReady(d.id(), tenant, d.arev()));
        return true;
    }

    /** Escribe bajo el bloqueo del vídeo si sigue siendo el mismo análisis; false si cambió entretanto (lo recogerá la pasada siguiente). */
    private boolean save(UUID tenant, Due d, VideoKnowledgeIngest.Fetched f) {
        Optional<MediaVideo> locked = videos.lockById(d.id()).filter(v -> same(v, d));
        if (locked.isEmpty()) return false;
        knowledge.upsert(d.id(), tenant, f.doc(), f.markdown());
        chunks.replace(d.id(), tenant, d.arev(), f.chunks());
        locked.get().resetIngestFailures();
        return true;
    }

    private void failed(Due d, String reason) {
        try {
            write.executeWithoutResult(s -> videos.lockById(d.id()).filter(v -> same(v, d)).ifPresent(v -> {
                int n = v.recordIngestFailure();
                if (n >= MAX_FAILURES) {
                    v.markIngestFailed();
                    log.warn("Ingesta del conocimiento del vídeo {} (arev {}) abandonada tras {} fallos: {}", d.id(), d.arev(), n, reason);
                } else {
                    log.info("Ingesta del conocimiento del vídeo {} (arev {}) fallida ({}/{}): {}", d.id(), d.arev(), n, MAX_FAILURES, reason);
                }
            }));
        } catch (RuntimeException e) {
            log.warn("No se pudo anotar el fallo de ingesta del vídeo {}: {}", d.id(), e.getClass().getName());
        }
    }

    private void touch(Due d) {
        try {
            write.executeWithoutResult(s -> jdbc.update("UPDATE media_video SET updated_at = now() WHERE id = ? AND analysis_arev = ?", d.id(), d.arev()));
        } catch (RuntimeException e) {
            log.info("No se pudo aplazar la ingesta del vídeo {}: {}", d.id(), e.getClass().getName());
        }
    }

    private static boolean same(MediaVideo v, Due d) {
        return v.getProvider() == MediaProvider.VIDEO_SERVICE && d.externalId().equals(v.getExternalId())
                && Integer.valueOf(d.arev()).equals(v.getAnalysisArev()) && "ready".equals(v.getAnalysisStatus())
                && !MediaVideo.INGEST_FAILED.equals(v.getAnalysisError());
    }

    /**
     * Candado consultivo DE SESIÓN en una conexión propia mientras dura la pasada (las llamadas HTTP van fuera de toda transacción, así que
     * un candado de transacción no serviría). Sin espera: si otra réplica lo tiene, null. Se suelta antes de devolver la conexión; si no se
     * puede garantizar, la conexión se descarta.
     */
    private <T> T withTryLock(String key, Supplier<T> body) {
        Connection c;
        try {
            c = dataSource.getConnection();
        } catch (SQLException e) {
            log.info("Sin conexión para el candado de la ingesta: {}", e.getClass().getName());
            return null;
        }
        boolean locked = false;
        try {
            locked = lock(c, "SELECT pg_try_advisory_lock(hashtextextended(?, 0))", key);
            return locked ? body.get() : null;
        } catch (SQLException e) {
            log.info("Candado de la ingesta no disponible: {}", e.getClass().getName());
            return null;
        } finally {
            release(c, key, locked);
        }
    }

    private static boolean lock(Connection c, String sql, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static void release(Connection c, String key, boolean locked) {
        boolean clean = true;
        if (locked) {
            try {
                clean = lock(c, "SELECT pg_advisory_unlock(hashtextextended(?, 0))", key);
            } catch (SQLException e) {
                clean = false;
            }
        }
        try {
            if (clean) c.close();
            else c.abort(Runnable::run);   // la conexión podría seguir con el candado: nunca vuelve al pool
        } catch (SQLException ignored) {
            // nada más que hacer: la conexión ya no se usa
        }
    }
}
