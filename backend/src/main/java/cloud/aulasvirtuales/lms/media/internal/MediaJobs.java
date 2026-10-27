package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cuerpo de las tareas periódicas de vídeo. El sondeo es por institución (bloqueo asesor + reclamo atómico renovando updated_at);
 * las llamadas a Bunny siempre fuera de transacción. La cola de borrados es global y se reparte con SKIP LOCKED.
 */
@Component
public class MediaJobs {
    private static final Logger log = LoggerFactory.getLogger(MediaJobs.class);
    private static final int POLL_BATCH = 50;
    private static final int DELETE_BATCH = 20;

    private final MediaService media;
    private final RemoteDeletions deletions;
    private final BunnyHttpClient bunny;
    private final BunnyConfigProvider config;
    private final BunnyProperties props;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    MediaJobs(MediaService media, RemoteDeletions deletions, BunnyHttpClient bunny, BunnyConfigProvider config, BunnyProperties props,
              JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.media = media;
        this.deletions = deletions;
        this.bunny = bunny;
        this.config = config;
        this.props = props;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    /** El planificador lo comprueba una vez por pasada antes de recorrer las instituciones. */
    public boolean bunnyConfigured() { return config.current().isConfigured(); }

    /**
     * Relee los vídeos pendientes (CREATED/UPLOADING/PROCESSING) de la institución actual sin noticias desde hace poll-min-age, por
     * si el webhook no llegó. Una transacción corta reclama el lote (updated_at = now(): ni otra réplica ni la siguiente pasada lo
     * vuelven a pedir antes de poll-min-age) y la lectura en Bunny va después, sin conexión retenida. tenant_id explícito: el
     * predicado RLS de media_video lleva un OR (definer_lookup) y sin él no se usaría el índice por institución.
     */
    public int pollPending() {
        if (!config.current().isConfigured()) return 0;
        UUID tenant = TenantContext.require();
        Instant before = Instant.now().minus(props.pollMinAge());
        List<UUID> claimed = tx.execute(s -> {
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))", Boolean.class, "media-poll:" + tenant);
            if (!Boolean.TRUE.equals(locked)) return List.<UUID>of();
            return jdbc.queryForList("""
                    UPDATE media_video SET updated_at = now()
                     WHERE tenant_id = ? AND id IN (
                           SELECT id FROM media_video
                            WHERE tenant_id = ? AND provider = 'BUNNY' AND status IN ('CREATED','UPLOADING','PROCESSING') AND updated_at < ?
                            ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING id""", UUID.class, tenant, tenant, Timestamp.from(before), POLL_BATCH);
        });
        for (UUID id : claimed) media.refreshFromProvider(id);
        return claimed.size();
    }

    /** Borra en Bunny lo encolado (ítems eliminados, subidas descartadas). Un fallo solo reprograma el intento; un 404 cuenta como hecho. */
    public int processDeletions() {
        BunnyConfig c = config.current();
        if (!c.isConfigured()) return 0;
        int done = 0;
        for (RemoteDeletions.Due d : deletions.claim(DELETE_BATCH)) {
            if (!"BUNNY".equals(d.provider())) continue;   // los de VIDEO_SERVICE los despacha su propio proceso (se reintentan por backoff)
            if (!d.libraryId().equals(c.libraryId())) {
                deletions.failed(d.id(), "pertenece a otra biblioteca (" + d.libraryId() + ")");
                continue;
            }
            try {
                bunny.deleteVideo(c, d.externalId());
                deletions.done(d.id());
                done++;
            } catch (BunnyException e) {
                deletions.failed(d.id(), e.getMessage());
                if (d.attempts() >= 10) log.warn("El vídeo {} sigue sin poder borrarse en Bunny tras {} intentos", d.externalId(), d.attempts());
            }
        }
        return done;
    }
}
