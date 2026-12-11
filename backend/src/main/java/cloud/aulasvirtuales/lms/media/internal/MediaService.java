package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.AnalysisRequested;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.PlaybackUrl;
import cloud.aulasvirtuales.lms.media.RemoteUpload;
import cloud.aulasvirtuales.lms.media.UploadGrant;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import cloud.aulasvirtuales.lms.media.internal.videoservice.HubBlocks;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
import com.kiwikoders.video.PlaybackSigner;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.AnalysisAccepted;
import com.kiwikoders.video.model.CreateUploadRequest;
import com.kiwikoders.video.model.CreateUploadResult;
import com.kiwikoders.video.model.UploadTarget;
import com.kiwikoders.video.model.SubtitleTrack;
import com.kiwikoders.video.model.Video;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceStatus;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaVideoRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Transactional
public class MediaService implements Videos {

    static final String FALLBACK_TITLE = "Vídeo de YouTube";
    private static final int MAX_TITLE = 255;
    private static final Pattern CONTROL = Pattern.compile("\\p{Cc}");
    private static final Logger log = LoggerFactory.getLogger(MediaService.class);

    private final MediaVideoRepository videos;
    private final YouTubeTitles titles;
    private final VideoServiceConfigProvider videoServiceConfig;
    private final VideoServiceClients videoService;
    private final PlatformSettings settings;
    private final VideoServiceProperties videoServiceProps;
    private final RemoteDeletions deletions;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    /** How long an uncompleted S3 video counts toward the quota: the same period as the cleanup (app.material.orphan-asset-age). */
    private final Duration s3PendingTtl;

    public MediaService(MediaVideoRepository videos, YouTubeTitles titles, VideoServiceConfigProvider videoServiceConfig,
                        VideoServiceClients videoService, PlatformSettings settings, VideoServiceProperties videoServiceProps,
                        RemoteDeletions deletions, JdbcTemplate jdbc, ApplicationEventPublisher events, PlatformTransactionManager txManager,
                        @Value("${app.material.orphan-asset-age:PT24H}") Duration s3PendingTtl) {
        this.s3PendingTtl = s3PendingTtl;
        this.videos = videos;
        this.titles = titles;
        this.videoServiceConfig = videoServiceConfig;
        this.videoService = videoService;
        this.settings = settings;
        this.videoServiceProps = videoServiceProps;
        this.deletions = deletions;
        this.jdbc = jdbc;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public YouTubeLink parseYouTube(String url) {
        return YouTubeLinks.parse(url).orElseThrow(() -> new DomainException(ErrorCode.LINK_INVALID, abbreviate(url)));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String youTubeTitle(YouTubeLink link) {
        return titles.title(link).orElse(FALLBACK_TITLE);
    }

    @Override
    public VideoView createYouTube(YouTubeLink link, String title, UUID createdBy) {
        String name = title == null || title.isBlank() ? FALLBACK_TITLE : truncate(title.strip());
        return view(videos.save(MediaVideo.youTube(UUID.randomUUID(), link, name, createdBy)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<VideoView> findByAsset(UUID assetId) {
        return videos.findByAssetId(assetId).map(MediaService::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<VideoView> find(UUID videoId) {
        return videos.findById(videoId).map(MediaService::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, VideoView> findAll(Collection<UUID> videoIds) {
        if (videoIds.isEmpty()) return Map.of();
        return videos.findAllById(videoIds).stream().map(MediaService::view).collect(Collectors.toMap(VideoView::id, Function.identity()));
    }

    @Override
    public void delete(UUID videoId) {
        videos.findById(videoId).ifPresent(v -> {
            if (v.getProvider() == MediaProvider.VIDEO_SERVICE) enqueueServiceDeletion(v.getExternalId());
            videos.delete(v);
            if (v.getProvider() == MediaProvider.S3) videos.flush();   // before the asset, which material deletes (Assets#delete)
        });
    }

    /**
     * Spec VIDEO_SERVICE §3.6: remote deletion enqueued in the same transaction that deletes the row (current project, idempotent). An
     * external_id without the {@code vid_…} shape was not created by this platform and is not enqueued; without a configured project only
     * a log trace remains.
     */
    private void enqueueServiceDeletion(String externalId) {
        if (!serviceId(externalId)) {
            log.warn("external_id del servicio de vídeo no válido ({}): no se encola su borrado remoto", abbreviate(externalId));
            return;
        }
        String project = videoServiceConfig.current().projectId();
        if (project.isEmpty()) {
            log.warn("Servicio de vídeo sin proyecto configurado: el vídeo remoto {} no se pudo encolar para borrado", externalId);
        } else {
            deletions.enqueue(MediaProvider.VIDEO_SERVICE.name(), project, externalId);
        }
    }

    private static final Pattern SERVICE_VIDEO_ID = Pattern.compile("^vid_[0-9A-HJKMNP-TV-Z]{26}$");

    private static boolean serviceId(String externalId) {
        return externalId != null && SERVICE_VIDEO_ID.matcher(externalId).matches();
    }

    // ------------------------------------------------------------------ in-house video service (spec VIDEO_SERVICE §3.3)

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean videoServiceConfigured() { return videoServiceConfig.current().isConfigured(); }

    /** La reserva de subida del servicio ({@code uploadTtlSec} que envía el cliente HTTP); la URL caduca antes y se renueva. */
    static final Duration VIDEO_SERVICE_RESERVATION = Duration.ofHours(24);
    /** Título remoto: el servicio admite hasta 200 caracteres. */
    private static final int VIDEO_SERVICE_MAX_TITLE = 200;
    /** Lo que el servicio rechaza en {@code filename} (spec §2.2): separadores de ruta, controles y caracteres de formato. */
    private static final Pattern UNSAFE_FILENAME = Pattern.compile("[/\\\\\\p{Cc}\\p{Cf}\\u2028\\u2029]");
    static final Duration ANALYSIS_AUDIT_EVERY = Duration.ofHours(1);
    static final String REMOTE_NOT_FOUND = "remote-not-found";
    private final AtomicReference<Instant> lastAnalysisAudit = new AtomicReference<>(Instant.MIN);

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RemoteUpload createRemoteUpload(UUID videoId, UUID tenantId, UUID itemId, String title, String filename, long sizeBytes,
                                           String contentType, Integer durationSeconds) {
        VideoServiceConfig c = videoServiceConfig.require();
        boolean analysis = c.analysisRequested();
        CreateUploadResult g;
        try {
            CreateUploadRequest req = createRequest(c, videoId, tenantId, itemId, title, filename, sizeBytes, contentType, durationSeconds, analysis);
            g = videoService.call(c, client -> client.createUpload(req));
        } catch (VideoServiceException e) {
            if (!analysis || !analysisUnavailable(e)) throw providerError(e);
            auditAnalysisUnavailable(e);
            try {
                // no se creó nada: se repite una vez sin análisis (el vídeo se sube y reproduce igual)
                CreateUploadRequest req = createRequest(c, videoId, tenantId, itemId, title, filename, sizeBytes, contentType, durationSeconds, false);
                g = videoService.call(c, client -> client.createUpload(req));
            } catch (VideoServiceException retry) {
                throw providerError(retry);
            }
        }
        // sin bloque upload (repetición por externalId de un vídeo que ya avanzó) o sin id vid_…: no hay a dónde subir
        UploadTarget target = g.uploadTarget().filter(u -> u.url() != null && !u.url().isEmpty()).orElse(null);
        if (target == null || !serviceId(g.id())) {
            throw providerError(new VideoServiceException(0, "UPLOAD_TARGET_MISSING", "respuesta sin URL de subida"));
        }
        return new RemoteUpload(g.id(), grant(target), Instant.now().plus(VIDEO_SERVICE_RESERVATION));
    }

    /** El cuerpo de siempre de {@code POST /v1/videos} (spec §2.2): perfil, duración e idioma solo si hay; {@code analysis} solo si se pide. */
    private static CreateUploadRequest createRequest(VideoServiceConfig c, UUID videoId, UUID tenantId, UUID itemId, String title, String filename,
                                                     long sizeBytes, String contentType, Integer durationSeconds, boolean analysis) {
        String name = title == null || title.isBlank() ? FALLBACK_SERVICE_TITLE : title.strip();
        if (name.codePointCount(0, name.length()) > VIDEO_SERVICE_MAX_TITLE) name = name.substring(0, name.offsetByCodePoints(0, VIDEO_SERVICE_MAX_TITLE));
        CreateUploadRequest.Builder b;
        try {
            b = CreateUploadRequest.builder(safeFilename(filename), sizeBytes, contentType);
        } catch (IllegalArgumentException | NullPointerException e) {
            // lo que el servicio rechazaría con 400 (el SDK lo valida antes de enviar)
            throw providerError(new VideoServiceException(400, "VALIDATION_ERROR", "datos de subida no válidos"));
        }
        b.externalId(videoId.toString()).collection(tenantId.toString()).title(name)
                .metadata(Map.of("tenantId", tenantId.toString(), "itemId", itemId.toString()))
                .retainOriginal(true).autoProcess(true).uploadTtlSec((int) VIDEO_SERVICE_RESERVATION.toSeconds());
        if (!c.profile().isBlank()) b.uploadProfile(c.profile());
        if (durationSeconds != null && durationSeconds > 0) b.durationSec(durationSeconds.doubleValue());
        if (analysis) b.analysis(true, c.analysisLanguage().isBlank() ? null : c.analysisLanguage());
        return b.build();
    }

    /** La URL firmada solo pasa al navegador: nunca se registra ni se guarda. */
    private static UploadGrant grant(UploadTarget t) {
        return new UploadGrant(t.url(), t.headers() == null ? Map.of() : Map.copyOf(t.headers()), t.expiresAt());
    }

    /**
     * Lo que AV usa de la vista {@code GET /v1/videos/:id} del SDK, con el mapeo de siempre: estado ausente → "", {@code analysisStatus}
     * "none" sin análisis o sin estado, y los códigos de error vacíos → null.
     */
    record RemoteView(String status, Double durationSec, Long bytes, String errorCode, String analysisStatus, Integer analysisArev,
                      String analysisError, List<String> subtitleLanguages, boolean storyboard) {
        private static final int MAX_LANGUAGES = 8;
        private static final java.util.regex.Pattern LANGUAGE = java.util.regex.Pattern.compile("^[A-Za-z0-9-]{1,16}$");

        static RemoteView of(Video v) {
            var a = v.analysis();
            return new RemoteView(v.status() == null ? "" : v.status(), v.durationSec(), v.bytes(), v.error() == null ? null : textOrNull(v.error().code()),
                    a == null || a.status() == null ? "none" : a.status(), a == null ? null : a.arev(),
                    a == null || a.error() == null ? null : textOrNull(a.error().code()), languages(v.subtitles()), v.storyboard() != null);
        }

        /** Solo el código de idioma de cada pista (nunca su URL), saneado: sin espacios, vacíos ni formas raras, sin repetidos, máximo 8. */
        private static List<String> languages(List<SubtitleTrack> tracks) {
            if (tracks == null) return List.of();
            var out = new java.util.LinkedHashSet<String>();
            for (SubtitleTrack t : tracks) {
                if (t == null || t.language() == null) continue;
                String code = t.language().trim();
                if (LANGUAGE.matcher(code).matches()) out.add(code);
                if (out.size() == MAX_LANGUAGES) break;
            }
            return List.copyOf(out);
        }

        /** {@code complete} con 202: solo el estado. */
        static RemoteView statusOnly(String status) {
            return new RemoteView(status == null ? "" : status, null, null, null, "none", null, null, List.of(), false);
        }

        private static String textOrNull(String s) { return s == null || s.isEmpty() ? null : s; }
    }

    private static final String FALLBACK_SERVICE_TITLE = "Vídeo";

    /** El nombre solo da la extensión de la clave del objeto: lo que el servicio rechazaría se sustituye por «_». */
    static String safeFilename(String filename) {
        String f = filename == null ? "" : UNSAFE_FILENAME.matcher(filename.strip()).replaceAll("_");
        if (f.isEmpty()) return "video";
        return f.codePointCount(0, f.length()) > 255 ? f.substring(f.offsetByCodePoints(f.length(), -255)) : f;   // conserva la extensión
    }

    private static boolean analysisUnavailable(VideoServiceException e) {
        return (e.status() == 403 && "ANALYSIS_NOT_ENABLED".equals(e.code())) || (e.status() == 501 && "ANALYSIS_DISABLED".equals(e.code()));
    }

    /** Como mucho una vez por hora (en memoria, por proceso): un proyecto sin análisis lo rechazaría en cada subida. */
    private void auditAnalysisUnavailable(VideoServiceException e) {
        Instant now = Instant.now();
        Instant last = lastAnalysisAudit.get();
        if (now.isBefore(last.plus(ANALYSIS_AUDIT_EVERY)) || !lastAnalysisAudit.compareAndSet(last, now)) return;
        log.warn("El servicio de vídeo rechaza el análisis ({} {})", e.status(), e.code());
        try {
            UUID actor = AuthenticatedPrincipal.find().map(AuthenticatedPrincipal::userId).orElseGet(TenantContext::require);
            settings.recordAudit(actor, "videoservice.analysis.unavailable", null, "status=" + e.status() + " code=" + e.code());
        } catch (RuntimeException ex) {
            log.warn("No se pudo auditar videoservice.analysis.unavailable: {}", ex.getClass().getSimpleName());
        }
    }

    @Override
    public VideoView registerVideoService(UUID videoId, RemoteUpload remote, String title, long declaredBytes, UUID createdBy) {
        return view(videos.save(MediaVideo.videoService(videoId, remote.externalId(), truncate(title), declaredBytes, createdBy,
                remote.reservationExpiresAt())));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void discardRemoteUpload(RemoteUpload remote) {
        try {
            videoService.call(videoServiceConfig.require(), client -> client.deleteVideo(remote.externalId(), true));
        } catch (RuntimeException e) {
            // de mejor esfuerzo: el vídeo remoto queda sin registro; su reserva caduca a las 24 h en el servicio
            log.warn("No se pudo borrar el vídeo remoto {} sin registro: {}", remote.externalId(), e.getClass().getSimpleName());
        }
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VideoView completeVideoServiceUpload(UUID videoId, Integer durationSeconds) {
        MediaVideo row = serviceVideo(videoId);
        if (row.getStatus() == VideoStatus.READY) return view(row);       // terminal: no se vuelve a preguntar
        VideoServiceConfig c = videoServiceConfig.require();
        RemoteView remote;
        try {
            Double declared = durationSeconds == null ? null : durationSeconds.doubleValue();
            var r = videoService.call(c, client -> client.completeUpload(row.getExternalId(), declared));
            remote = r.videoView().map(RemoteView::of).orElseGet(() -> RemoteView.statusOnly(r.status()));
        } catch (VideoServiceException e) {
            if (e.status() == 409 && "UPLOAD_NOT_FOUND".equals(e.code())) throw new DomainException(ErrorCode.VIDEO_UPLOAD_NOT_VISIBLE);
            String reason = finalCompleteError(e);
            if (reason == null) throw providerError(e);                  // configuración o capacidad: la reserva sigue, se reintenta luego
            return markServiceFailed(videoId, row.getExternalId(), reason);
        }
        return applyServiceView(videoId, row.getExternalId(), remote);
    }

    /** Fallos de {@code complete} que dejan el vídeo FAILED (spec §2.4): el código del servicio, o null si no es final. */
    private static String finalCompleteError(VideoServiceException e) {
        if (e.status() == 404) return REMOTE_NOT_FOUND;
        boolean fin = (e.status() == 422 && ("UPLOAD_SIZE_MISMATCH".equals(e.code()) || "UPLOAD_INVALID".equals(e.code())))
                || (e.status() == 410 && "UPLOAD_EXPIRED".equals(e.code()))
                || (e.status() == 409 && "UPLOAD_NOT_PENDING".equals(e.code()));
        return fin ? e.code() : null;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UploadGrant renewVideoServiceUpload(UUID videoId) {
        MediaVideo row = serviceVideo(videoId);
        if (row.getStatus() != VideoStatus.CREATED) throw new DomainException(ErrorCode.VIDEO_UPLOAD_NOT_PENDING);
        VideoServiceConfig c = videoServiceConfig.require();
        UploadTarget g;
        try {
            g = videoService.call(c, client -> client.renewUpload(row.getExternalId()));
        } catch (VideoServiceException e) {
            if (e.status() == 410) {
                markServiceFailed(videoId, row.getExternalId(), "UPLOAD_EXPIRED");
                throw new DomainException(ErrorCode.VIDEO_UPLOAD_EXPIRED);
            }
            if (e.status() == 404) {
                markServiceFailed(videoId, row.getExternalId(), REMOTE_NOT_FOUND);
                throw new DomainException(ErrorCode.VIDEO_UPLOAD_NOT_PENDING);
            }
            if (e.status() == 409 && "UPLOAD_NOT_PENDING".equals(e.code())) throw new DomainException(ErrorCode.VIDEO_UPLOAD_NOT_PENDING);
            throw providerError(e);
        }
        if (g.url() == null || g.url().isEmpty()) {
            throw providerError(new VideoServiceException(0, "UPLOAD_TARGET_MISSING", "respuesta sin URL de subida"));
        }
        return grant(g);
    }

    /** Fila VIDEO_SERVICE de la institución (lectura corta); 404 si es de otro proveedor o de otra institución. */
    private MediaVideo serviceVideo(UUID videoId) {
        return tx.execute(s -> videos.findById(videoId).filter(v -> v.getProvider() == MediaProvider.VIDEO_SERVICE))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Aplica lo que devolvió {@code complete} bajo FOR UPDATE de la fila. El análisis no se toca: un 202 no lo trae y sería «none»; lo
     * actualizan la relectura y el webhook. {@link VideoStatusChanged} solo si cambia el estado.
     */
    private VideoView applyServiceView(UUID videoId, String externalId, RemoteView r) {
        Optional<VideoStatus> next = VideoServiceStatus.fromApi(r.status());
        return lockedServiceRow(videoId, externalId, v -> next.isPresent() && v.applyRemoteVideoService(next.get(), r.durationSec(), r.bytes(),
                "deleted".equals(r.status()) ? "remote-deleted" : r.errorCode(), v.getAnalysisStatus(), v.getAnalysisArev(), v.getAnalysisError()));
    }

    private VideoView markServiceFailed(UUID videoId, String externalId, String reason) {
        return lockedServiceRow(videoId, externalId, v -> v.markFailed(reason));
    }

    private VideoView lockedServiceRow(UUID videoId, String externalId, Predicate<MediaVideo> change) {
        return tx.execute(s -> {
            MediaVideo v = videos.lockById(videoId).filter(x -> x.getProvider() == MediaProvider.VIDEO_SERVICE)
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (!externalId.equals(v.getExternalId())) return view(v);       // la fila cambió entre la llamada y el bloqueo (restauración)
            VideoStatus before = v.getStatus();
            if (change.test(v)) {
                videos.flush();                                              // el uso de cuota queda al día para quien llama
                if (v.getStatus() != before) events.publishEvent(new VideoStatusChanged(v.getId(), v.getStatus()));
            }
            return view(v);
        });
    }

    private static DomainException providerError(VideoServiceException e) {
        log.warn("El servicio de vídeo falló: {} {}", e.status(), e.code());
        // a ComputeHub block (suspended, turned off, cap reached) is named for the user instead of a generic provider failure
        return HubBlocks.errorFor(e).map(code -> new DomainException(code))
                .orElseGet(() -> new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, e.status()));
    }

    @Override
    @Transactional(readOnly = true)
    public long videoBytesInUse() { return videos.videoBytesInUse(Instant.now().minus(s3PendingTtl)); }

    @Override
    public VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy) {
        return view(videos.save(MediaVideo.s3(UUID.randomUUID(), assetId, truncate(title), declaredBytes, createdBy)));
    }

    /** Bajo FOR UPDATE de la fila (quien llama ya tiene el curso: orden curso → vídeo). El flush deja el uso de cuota al día. */
    @Override
    public VideoView markS3Ready(UUID videoId, long sizeBytes, Integer durationSeconds) {
        MediaVideo v = videos.lockById(videoId).filter(x -> x.getProvider() == MediaProvider.S3)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.markUploaded(sizeBytes, durationSeconds)) {
            videos.flush();
            events.publishEvent(new VideoStatusChanged(v.getId(), VideoStatus.READY));
        }
        return view(v);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> staleS3Uploads(Instant before) {
        return videos.idsCreatedBefore(MediaProvider.S3, List.of(VideoStatus.CREATED), before);
    }

    /**
     * Errores de un vídeo VIDEO_SERVICE cuya subida se abandonó: la reserva caducó, o el servicio ya no lo tiene. El sondeo deja así
     * (FAILED) las subidas sin completar mucho antes de las 48 h de la limpieza, por eso cuentan como candidatas además de CREATED.
     */
    private static final String[] SERVICE_ABANDONED_ERRORS = {"UPLOAD_EXPIRED", REMOTE_NOT_FOUND, "remote-deleted"};

    /**
     * Candidate abandoned uploads of the video service (if configured): CREATED, or already FAILED because the upload was abandoned (spec
     * VIDEO_SERVICE §3.4).
     */
    @Override
    @Transactional(readOnly = true)
    public List<UUID> staleUploads(Instant before) {
        if (!videoServiceConfig.current().isConfigured()) return List.of();
        return jdbc.queryForList("""
                SELECT id FROM media_video
                 WHERE provider = 'VIDEO_SERVICE' AND created_at < ?
                   AND (status = 'CREATED' OR (status = 'FAILED' AND error = ANY (?)))""",
                UUID.class, Timestamp.from(before), SERVICE_ABANDONED_ERRORS);
    }

    /**
     * A candidate counts as abandoned if, once reread, the video service reports it {@code failed}/{@code deleted} because of the upload,
     * or does not know it (404).
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Set<UUID> confirmAbandoned(Collection<UUID> candidates) {
        Set<UUID> confirmed = new LinkedHashSet<>();
        for (UUID id : candidates) {
            refreshFromProvider(id).ifPresent(v -> {
                if (v.status() == VideoStatus.FAILED && serviceAbandonedError(id)) confirmed.add(id);
            });
        }
        return confirmed;
    }

    private boolean serviceAbandonedError(UUID videoId) {
        String error = tx.execute(s -> videos.findById(videoId).map(MediaVideo::getError).orElse(null));
        return error != null && List.of(SERVICE_ABANDONED_ERRORS).contains(error);
    }

    /** Predicate for "still abandoned": a video service row FAILED because its upload was abandoned (what {@link #confirmAbandoned} confirmed). */
    private static final String ABANDONED = "id = ? AND provider = 'VIDEO_SERVICE' AND status = 'FAILED' AND error = ANY (?)";

    /**
     * Locks the row (FOR UPDATE) only if it is still abandoned ({@link #ABANDONED}). The cleanup calls this with the course already locked
     * (order course → video) and before removing the item; false = it is kept.
     */
    @Override
    public boolean lockAbandoned(UUID videoId) {
        return !jdbc.queryForList("SELECT id FROM media_video WHERE " + ABANDONED + " FOR UPDATE", UUID.class,
                videoId, SERVICE_ABANDONED_ERRORS).isEmpty();
    }

    /** Conditional DELETE (same predicate as {@link #lockAbandoned}) with the remote deletion enqueued; false if it was no longer abandoned. */
    @Override
    public boolean deleteAbandoned(UUID videoId) {
        List<String> removed = jdbc.queryForList("DELETE FROM media_video WHERE " + ABANDONED + " RETURNING external_id", String.class,
                videoId, SERVICE_ABANDONED_ERRORS);
        removed.forEach(this::enqueueServiceDeletion);
        return !removed.isEmpty();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> retiredVideos() {
        return jdbc.queryForList("SELECT id FROM media_video WHERE error = ? ORDER BY id", UUID.class, MediaVideo.RETIRED_PROVIDER);
    }

    /**
     * Spec VIDEO_SERVICE §3.4: {@code GET /v1/videos/<id>} outside any transaction and then, under {@code FOR UPDATE} of the row, the API's
     * view is applied (state and analysis; never what a webhook said). 404 (or an id without the {@code vid_…} shape, without asking) →
     * FAILED with {@code remote-not-found}, except for a READY. If the service does not respond nothing changes and polling rereads it
     * later. {@link VideoStatusChanged} only goes out if the state changed (not the progress), so repeated notices have no effect.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<VideoView> refreshFromProvider(UUID videoId) {
        String externalId = tx.execute(s -> videos.findById(videoId).filter(v -> v.getProvider() == MediaProvider.VIDEO_SERVICE)
                .map(MediaVideo::getExternalId).orElse(null));
        if (externalId == null) return Optional.empty();
        VideoServiceConfig c = videoServiceConfig.current();
        if (!c.isConfigured()) return Optional.empty();
        Optional<RemoteView> remote;
        if (!serviceId(externalId)) {
            remote = Optional.empty();
        } else {
            try {
                remote = readServiceVideo(c, externalId);                     // outside any transaction
            } catch (VideoServiceException e) {
                log.info("No se pudo leer el vídeo …{} en el servicio de vídeo: {} {}",
                        externalId.substring(Math.max(0, externalId.length() - 8)), e.status(), e.code());
                return Optional.empty();
            }
        }
        return tx.execute(s -> videos.lockById(videoId).map(v -> {
            // the external_id changed between the read and the lock (restore): what was read does not belong to this row
            if (v.getProvider() != MediaProvider.VIDEO_SERVICE || !externalId.equals(v.getExternalId())) return view(v);
            VideoStatus before = v.getStatus();
            boolean changed = remote.map(r -> applyServiceRemote(v, r)).orElseGet(() -> v.markFailed(REMOTE_NOT_FOUND));
            if (changed && v.getStatus() != before) events.publishEvent(new VideoStatusChanged(v.getId(), v.getStatus()));
            return view(v);
        }));
    }

    /** La vista del servicio; {@code 404} → vacío. */
    private Optional<RemoteView> readServiceVideo(VideoServiceConfig c, String externalId) {
        return videoService.call(c, client -> client.findVideo(externalId)).map(RemoteView::of);
    }

    /** Estado (mapeado) y análisis de la vista completa del servicio; un estado desconocido no cambia nada. */
    private static boolean applyServiceRemote(MediaVideo v, RemoteView r) {
        Optional<VideoStatus> next = VideoServiceStatus.fromApi(r.status());
        if (next.isEmpty()) return false;
        return v.applyRemoteVideoService(next.get(), r.durationSec(), r.bytes(), "deleted".equals(r.status()) ? "remote-deleted" : r.errorCode(),
                r.analysisStatus(), r.analysisArev(), r.analysisError())
                | v.applySubtitles(String.join(",", r.subtitleLanguages()), r.storyboard());
    }

    /** Valores de {@code analysis_status} que dan el análisis de un {@code arev} por terminado. */
    static final String ANALYSIS_QUEUED = "queued";
    private static final Set<String> ACCEPTED_ANALYSIS_STATUSES = Set.of(ANALYSIS_QUEUED, "running", "ready", "failed");
    static final String ANALYSIS_READY = "ready";
    static final String ANALYSIS_FAILED = "failed";

    /**
     * Aviso del servicio de vídeo ya verificado (llega sin institución): localiza la institución con
     * {@code media_video_tenant_by_provider} (SECURITY DEFINER + definer_lookup, V37) y relee el vídeo por API en su contexto. Un id
     * desconocido no hace nada y no se distingue hacia fuera. Debounce (spec §3.4): los avisos del vídeo no releen un READY ni uno releído
     * hace menos de {@link #WEBHOOK_DEBOUNCE} (salvo CREATED); los de análisis solo se saltan si ese {@code arev} ya está ready/failed.
     * Lo que se salte lo recoge el sondeo.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onVideoServiceWebhook(String videoId, String event, Integer arev) {
        UUID tenant = jdbc.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, videoId);
        if (tenant == null) return;
        boolean analysisEvent = event != null && event.startsWith("video.analysis_");
        TenantContext.runAs(tenant, () -> {
            Instant now = Instant.now();
            UUID id = tx.execute(s -> videos.findByProviderAndExternalId(MediaProvider.VIDEO_SERVICE, videoId)
                    .filter(v -> analysisEvent ? !analysisSettled(v, arev) : !recentlyRead(v, now)).map(MediaVideo::getId).orElse(null));
            if (id != null) refreshFromProvider(id);
        });
    }

    private static boolean analysisSettled(MediaVideo v, Integer arev) {
        boolean settled = ANALYSIS_READY.equals(v.getAnalysisStatus()) || ANALYSIS_FAILED.equals(v.getAnalysisStatus());
        return settled && arev != null && arev.equals(v.getAnalysisArev());
    }

    /**
     * Pide (o repite, con {@code reanalyze}) el análisis de un vídeo ya subido (brief «transcripción bajo demanda»). La llamada HTTP va
     * fuera de transacción y el resultado se guarda en una corta. {@code regenerateAssets} es siempre false. Nunca se registra el
     * {@code analysisId} ni el texto de la excepción del SDK.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AnalysisRequested requestAnalysis(UUID videoId, boolean reanalyze) {
        String external = tx.execute(s -> videos.findById(videoId)
                .filter(v -> v.getProvider() == MediaProvider.VIDEO_SERVICE && v.getStatus() == VideoStatus.READY)
                .map(MediaVideo::getExternalId).orElse(null));
        if (external == null) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
        VideoServiceConfig c = videoServiceConfig.require();
        AnalysisAccepted accepted;
        try {
            accepted = videoService.call(c, client -> reanalyze ? client.requestAnalysis(external, true, false) : client.requestAnalysis(external));
        } catch (VideoServiceException e) {
            if (analysisUnavailable(e)) {
                auditAnalysisUnavailable(e);
                throw new DomainException(ErrorCode.VIDEO_ANALYSIS_NOT_ENABLED);
            }
            if (e.status() == 409 && "ANALYSIS_EXISTS".equals(e.code())) throw new DomainException(ErrorCode.VIDEO_ANALYSIS_EXISTS);
            if (e.status() == 409 && "VIDEO_NOT_READY".equals(e.code())) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
            if (e.status() == 429 && "BUDGET_EXCEEDED".equals(e.code())) throw new DomainException(ErrorCode.VIDEO_ANALYSIS_BUDGET_EXCEEDED);
            throw providerError(e);
        }
        int arev = accepted.arev();
        String status = accepted.status() != null && ACCEPTED_ANALYSIS_STATUSES.contains(accepted.status()) ? accepted.status() : ANALYSIS_QUEUED;   // el CHECK de analysis_status no admite otro valor
        tx.executeWithoutResult(s -> videos.lockById(videoId)
                .filter(v -> external.equals(v.getExternalId()))          // la fila pudo cambiar (restauración) mientras se esperaba
                .ifPresent(v -> v.analysisRequested(arev, status)));
        try {
            UUID actor = AuthenticatedPrincipal.find().map(AuthenticatedPrincipal::userId).orElseGet(TenantContext::require);
            settings.recordAudit(actor, "videoservice.analysis.requested", videoId.toString(), "arev=" + arev + (reanalyze ? " reanalyze" : ""));
        } catch (RuntimeException ex) {
            log.warn("No se pudo auditar videoservice.analysis.requested: {}", ex.getClass().getSimpleName());
        }
        return new AnalysisRequested(arev, status);
    }

    /** YouTube or video service; an S3 video is signed by material (404 here). */
    @Override
    @Transactional(readOnly = true)
    public PlaybackUrl playbackUrl(UUID videoId) {
        MediaVideo v = videos.findById(videoId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.getProvider() == MediaProvider.S3) throw new DomainException(ErrorCode.NOT_FOUND);   // la firma material (Assets)
        if (v.getProvider() == MediaProvider.YOUTUBE) return new PlaybackUrl(new YouTubeLink(v.getExternalId()).embedUrl(), PlaybackUrl.YOUTUBE, null, null, null);
        return videoServicePlayback(v);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> posterUrls(Collection<UUID> videoIds) { return posterUrls(videoIds, Instant.now()); }

    /** El servicio rechaza más de 24 h; se deja un minuto de margen por si su reloj va unos segundos por detrás. */
    static final Duration POSTER_MAX_AHEAD = Duration.ofHours(24).minusSeconds(60);

    /** Inicio de la hora siguiente (UTC) más la validez, acotado a {@link #POSTER_MAX_AHEAD} desde {@code now}: no depende solo de la configuración. */
    static long posterExp(Instant now, Duration validity) {
        return Math.min(now.truncatedTo(ChronoUnit.HOURS).plus(Duration.ofHours(1)).plus(validity).getEpochSecond(),
                now.plus(POSTER_MAX_AHEAD).getEpochSecond());
    }

    /**
     * La caducidad es el inicio de la hora siguiente (UTC) más {@code poster-validity}: dentro de una misma hora la URL es idéntica
     * (el navegador reutiliza la imagen) y cada una vale entre {@code poster-validity} y una hora más. {@code now} es la costura de las pruebas.
     */
    Map<UUID, String> posterUrls(Collection<UUID> videoIds, Instant now) {
        if (videoIds.isEmpty()) return Map.of();
        VideoServiceConfig c = videoServiceConfig.current();   // una lectura por llamada, no por vídeo
        if (!c.isConfigured()) return Map.of();
        long exp = posterExp(now, videoServiceProps.posterValidity());
        String delivery = c.deliveryBaseUrl().replaceAll("/+$", "") + "/p/" + c.projectId() + "/" + exp + "/";
        Map<UUID, String> out = new HashMap<>();
        for (MediaVideo v : videos.findAllById(videoIds)) {
            if (v.getProvider() != MediaProvider.VIDEO_SERVICE || v.getStatus() != VideoStatus.READY) continue;
            String vid = v.getExternalId();
            out.put(v.getId(), delivery + PlaybackSigner.sign(c.playbackSecret(), vid, exp) + "/" + vid + "/poster.jpg");
        }
        return out;
    }

    /**
     * VIDEO_SERVICE (spec §3.5): el token se firma aquí con el secreto de reproducción y no se llama al servicio. Se reproduce
     * mientras PROCESSING o READY (el servicio sirve la calidad que ya tenga); CREATED aún no tiene archivo.
     */
    private PlaybackUrl videoServicePlayback(MediaVideo v) {
        if (v.getStatus() != VideoStatus.PROCESSING && v.getStatus() != VideoStatus.READY) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
        VideoServiceConfig c = videoServiceConfig.current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        Instant expiresAt = Instant.now().plus(videoServiceProps.playbackTtl()).truncatedTo(ChronoUnit.SECONDS);
        long exp = expiresAt.getEpochSecond();
        String vid = v.getExternalId();
        String sig = PlaybackSigner.sign(c.playbackSecret(), vid, exp);
        String delivery = c.deliveryBaseUrl().replaceAll("/+$", "");
        return new PlaybackUrl(delivery + "/embed/" + vid + "?t=" + c.projectId() + "." + exp + "." + sig + "&progress=5",
                PlaybackUrl.VIDEO_SERVICE, delivery + "/p/" + c.projectId() + "/" + exp + "/" + sig + "/" + vid, c.deliveryOrigin(), expiresAt);
    }

    /** A video reread less than this ago is not reread again by a webhook notice. */
    static final Duration WEBHOOK_DEBOUNCE = Duration.ofSeconds(10);

    private static boolean recentlyRead(MediaVideo v, Instant now) {
        if (v.getStatus() == VideoStatus.READY) return true;
        return v.getStatus() != VideoStatus.CREATED && v.getUpdatedAt().isAfter(now.minus(WEBHOOK_DEBOUNCE));
    }

    /**
     * Is there any VIDEO_SERVICE video in any institution? (portal, without institution): it prevents changing the service's project,
     * whose ids go in the playback tokens. It walks the institutions (media_video has forced RLS) with a short transaction in each one.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean hasVideoServiceVideos() {
        for (UUID tenant : jdbc.queryForList("SELECT id FROM tenant ORDER BY id", UUID.class)) {
            Boolean found = TenantContext.runAs(tenant, () -> tx.execute(s -> jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM media_video WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE')", Boolean.class, tenant)));
            if (Boolean.TRUE.equals(found)) return true;
        }
        return false;
    }

    static VideoView view(MediaVideo v) {
        String embed = v.getProvider() == MediaProvider.YOUTUBE ? new YouTubeLink(v.getExternalId()).embedUrl() : null;
        return new VideoView(v.getId(), v.getProvider(), v.getExternalId(), v.getTitle(), v.getStatus(), v.getDurationSeconds(),
                v.getSizeBytes(), v.getThumbnailUrl(), embed, v.getAssetId(),
                v.getProvider() == MediaProvider.VIDEO_SERVICE ? v.getAnalysisStatus() : null,
                v.getProvider() == MediaProvider.VIDEO_SERVICE ? languagesOf(v.getSubtitleLanguages()) : List.of(),
                v.getProvider() == MediaProvider.VIDEO_SERVICE && v.isStoryboard());
    }

    private static List<String> languagesOf(String csv) {
        return csv == null || csv.isEmpty() ? List.of() : List.of(csv.split(","));
    }

    /** Recorta a 255 puntos de código (nunca parte un par sustituto). */
    static String truncate(String s) {
        return s.codePointCount(0, s.length()) > MAX_TITLE ? s.substring(0, s.offsetByCodePoints(0, MAX_TITLE)) : s;
    }

    /** Para mensajes y logs: sin caracteres de control y a 80 puntos de código como máximo. */
    static String abbreviate(String url) {
        if (url == null) return "";
        String clean = CONTROL.matcher(url).replaceAll(" ");
        return clean.codePointCount(0, clean.length()) > 80 ? clean.substring(0, clean.offsetByCodePoints(0, 80)) + "…" : clean;
    }
}
