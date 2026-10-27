package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import com.kiwikoders.video.VideoServiceException;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cuerpo de las tareas periódicas de vídeo (Bunny y servicio de vídeo propio). El sondeo es por institución (bloqueo asesor + reclamo
 * atómico renovando updated_at); las llamadas a los proveedores siempre fuera de transacción. La cola de borrados es global y se
 * reparte con SKIP LOCKED; solo se reclaman los borrados de los proveedores configurados.
 */
@Component
public class MediaJobs {
    private static final Logger log = LoggerFactory.getLogger(MediaJobs.class);
    private static final int POLL_BATCH = 50;
    /** Vídeos VIDEO_SERVICE ya READY cuyo análisis sigue en curso: lote aparte y más corto (spec VIDEO_SERVICE §3.4). */
    private static final int ANALYSIS_POLL_BATCH = 20;
    private static final int DELETE_BATCH = 20;
    /** Spec VIDEO_SERVICE §3.6: tras el primer 200 se repite el borrado una vez, una hora después. */
    static final Duration COURTESY_RETRY = Duration.ofHours(1);

    private final MediaService media;
    private final RemoteDeletions deletions;
    private final BunnyHttpClient bunny;
    private final BunnyConfigProvider config;
    private final VideoServiceClients videoService;
    private final VideoServiceConfigProvider videoServiceConfig;
    private final BunnyProperties props;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    MediaJobs(MediaService media, RemoteDeletions deletions, BunnyHttpClient bunny, BunnyConfigProvider config,
              VideoServiceClients videoService, VideoServiceConfigProvider videoServiceConfig, BunnyProperties props,
              JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.media = media;
        this.deletions = deletions;
        this.bunny = bunny;
        this.config = config;
        this.videoService = videoService;
        this.videoServiceConfig = videoServiceConfig;
        this.props = props;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    /** El planificador lo comprueba una vez por pasada antes de recorrer las instituciones. */
    public boolean bunnyConfigured() { return config.current().isConfigured(); }

    public boolean videoServiceConfigured() { return videoServiceConfig.current().isConfigured(); }

    /** Proveedores remotos configurados ahora mismo ('BUNNY', 'VIDEO_SERVICE'). */
    private List<String> configuredProviders() {
        List<String> p = new ArrayList<>(2);
        if (bunnyConfigured()) p.add("BUNNY");
        if (videoServiceConfigured()) p.add("VIDEO_SERVICE");
        return p;
    }

    /**
     * Relee los vídeos pendientes (CREATED/UPLOADING/PROCESSING) de la institución actual sin noticias desde hace poll-min-age, por
     * si el webhook no llegó; solo de los proveedores configurados. Para VIDEO_SERVICE también los READY con el análisis en curso
     * (queued/running), en un segundo reclamo acotado a {@value #ANALYSIS_POLL_BATCH}. Una transacción corta reclama el lote
     * (updated_at = now(): ni otra réplica ni la siguiente pasada lo vuelven a pedir antes de poll-min-age) y la lectura en el
     * proveedor va después, sin conexión retenida; {@link MediaService#refreshFromProvider} despacha por proveedor. tenant_id
     * explícito: el predicado RLS de media_video lleva un OR (definer_lookup) y sin él no se usaría el índice por institución.
     */
    public int pollPending() {
        List<String> providers = configuredProviders();
        if (providers.isEmpty()) return 0;
        UUID tenant = TenantContext.require();
        Timestamp before = Timestamp.from(Instant.now().minus(props.pollMinAge()));
        String[] wanted = providers.toArray(String[]::new);
        List<UUID> claimed = tx.execute(s -> {
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))", Boolean.class, "media-poll:" + tenant);
            if (!Boolean.TRUE.equals(locked)) return List.<UUID>of();
            List<UUID> ids = new ArrayList<>(jdbc.queryForList("""
                    UPDATE media_video SET updated_at = now()
                     WHERE tenant_id = ? AND id IN (
                           SELECT id FROM media_video
                            WHERE tenant_id = ? AND provider = ANY (?) AND status IN ('CREATED','UPLOADING','PROCESSING') AND updated_at < ?
                            ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING id""", UUID.class, tenant, tenant, wanted, before, POLL_BATCH));
            if (providers.contains("VIDEO_SERVICE")) {
                ids.addAll(jdbc.queryForList("""
                        UPDATE media_video SET updated_at = now()
                         WHERE tenant_id = ? AND id IN (
                               SELECT id FROM media_video
                                WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE' AND status = 'READY'
                                  AND analysis_status IN ('queued','running') AND updated_at < ?
                                ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED)
                        RETURNING id""", UUID.class, tenant, tenant, before, ANALYSIS_POLL_BATCH));
            }
            return ids;
        });
        for (UUID id : claimed) media.refreshFromProvider(id);
        return claimed.size();
    }

    /**
     * Borra en el proveedor lo encolado (ítems eliminados, subidas descartadas), solo de los proveedores configurados: los demás se
     * quedan en la cola sin gastar intentos. Un fallo solo reprograma el intento; un 404 cuenta como hecho. VIDEO_SERVICE: el primer
     * 200 no lo da por hecho, sino que programa un único reintento de cortesía a +1 h (spec §3.6); el siguiente 200/404 sí.
     */
    public int processDeletions() {
        List<String> providers = configuredProviders();
        if (providers.isEmpty()) return 0;
        BunnyConfig c = config.current();
        VideoServiceConfig vs = videoServiceConfig.current();
        int done = 0;
        for (RemoteDeletions.Due d : deletions.claim(DELETE_BATCH, providers)) {
            boolean finished = "VIDEO_SERVICE".equals(d.provider()) ? deleteFromVideoService(vs, d) : deleteFromBunny(c, d);
            if (finished) done++;
        }
        return done;
    }

    private boolean deleteFromBunny(BunnyConfig c, RemoteDeletions.Due d) {
        if (!d.libraryId().equals(c.libraryId())) {
            deletions.failed(d.id(), "pertenece a otra biblioteca (" + d.libraryId() + ")");
            return false;
        }
        try {
            bunny.deleteVideo(c, d.externalId());
            deletions.done(d.id());
            return true;
        } catch (BunnyException e) {
            deletions.failed(d.id(), e.getMessage());
            if (d.attempts() >= 10) log.warn("El vídeo {} sigue sin poder borrarse en Bunny tras {} intentos", d.externalId(), d.attempts());
            return false;
        }
    }

    private boolean deleteFromVideoService(VideoServiceConfig c, RemoteDeletions.Due d) {
        if (!d.libraryId().equals(c.projectId())) {
            deletions.failed(d.id(), "pertenece a otro proyecto (" + d.libraryId() + ")");
            return false;
        }
        try {
            boolean deletedNow = deleteRemote(c, d.externalId());
            if (deletedNow && !d.courtesy()) {
                deletions.courtesyRetry(d.id(), COURTESY_RETRY);
                return false;
            }
            deletions.done(d.id());
            return true;
        } catch (VideoServiceException e) {
            deletions.failed(d.id(), e.status() + " " + e.code());      // nunca el mensaje del SDK (puede llevar el host)
            if (d.attempts() >= 10) log.warn("El vídeo {} sigue sin poder borrarse en el servicio de vídeo tras {} intentos", d.externalId(), d.attempts());
            return false;
        }
    }

    /**
     * Borrar algo que ya no existe cuenta como hecho (la cola reintenta sin miedo): true si el servicio lo borró ahora, false si ya no lo
     * conocía ({@code 404}, que el SDK lanza como excepción).
     */
    private boolean deleteRemote(VideoServiceConfig c, String externalId) {
        try {
            videoService.call(c, client -> client.deleteVideo(externalId, true));
            return true;
        } catch (VideoServiceException e) {
            if (e.status() != 404) throw e;
            return false;
        }
    }
}
