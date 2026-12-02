package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.AnalysisRequested;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.PlaybackUrl;
import cloud.aulasvirtuales.lms.media.RemoteUpload;
import cloud.aulasvirtuales.lms.media.RemoteVideo;
import cloud.aulasvirtuales.lms.media.TusUpload;
import cloud.aulasvirtuales.lms.media.UploadGrant;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoLimits;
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
import cloud.aulasvirtuales.lms.media.internal.domain.MediaCollection;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaCollectionRepository;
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
import java.util.ArrayList;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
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
    /** Nombre de miniatura que devuelve Bunny ("thumbnail.jpg"); cualquier otra cosa no se convierte en URL. */
    private static final Pattern THUMBNAIL = Pattern.compile("^(?!\\.)[A-Za-z0-9._-]{1,100}$");
    /**
     * GUID de Bunny en su forma canónica (minúsculas, como Bunny los guarda y devuelve). external_id es texto libre en la BD (p. ej.
     * una fila restaurada de un respaldo) y todas las instituciones comparten biblioteca y credenciales: solo un external_id con
     * exactamente esta forma se firma (TUS y reproducción concatenan sus campos sin separador), se relee o se borra en Bunny.
     */
    private static final Pattern BUNNY_GUID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private static boolean canonicalGuid(String externalId) {
        return externalId != null && BUNNY_GUID.matcher(externalId).matches();
    }

    /**
     * I-1: margen sobre lo declarado antes de dar un vídeo por abusivo. El tamaño de Bunny suma todas las resoluciones codificadas
     * (≈ 2 × el original en la práctica), de ahí el factor 3; los 100 MiB cubren vídeos pequeños declarados con poco margen.
     */
    static final long OVER_QUOTA_FACTOR = 3;
    static final long OVER_QUOTA_SLACK_BYTES = 100L * 1024 * 1024;

    /**
     * I-2: la limpieza (app.material.stale-upload-age, PT48H) borra las subidas sin terminar a las 48 h de crearse. Pasadas 47 h ya no
     * se firma (409) y ninguna firma caduca después de las 48 h: así nunca se limpia un vídeo cuya subida aún se está enviando.
     */
    static final Duration UPLOAD_WINDOW = Duration.ofHours(47);
    static final Duration UPLOAD_CUTOFF = Duration.ofHours(48);
    static final String NOT_FOUND_ERROR = "bunny-not-found";

    private static final Logger log = LoggerFactory.getLogger(MediaService.class);

    private final MediaVideoRepository videos;
    private final YouTubeTitles titles;
    private final MediaCollectionRepository collections;
    private final BunnyConfigProvider bunnyConfig;
    private final VideoServiceConfigProvider videoServiceConfig;
    private final BunnyHttpClient bunny;
    private final VideoServiceClients videoService;
    private final PlatformSettings settings;
    private final BunnyProperties bunnyProps;
    private final VideoServiceProperties videoServiceProps;
    private final RemoteDeletions deletions;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final ObjectProvider<VideoLimits> limits;
    /** Plazo en que un vídeo S3 sin completar cuenta en la cuota: el mismo de la limpieza (app.material.orphan-asset-age), ni antes ni después. */
    private final Duration s3PendingTtl;

    public MediaService(MediaVideoRepository videos, YouTubeTitles titles, MediaCollectionRepository collections, BunnyConfigProvider bunnyConfig,
                        VideoServiceConfigProvider videoServiceConfig, BunnyHttpClient bunny, VideoServiceClients videoService,
                        PlatformSettings settings, BunnyProperties bunnyProps, VideoServiceProperties videoServiceProps, RemoteDeletions deletions,
                        JdbcTemplate jdbc, ApplicationEventPublisher events, PlatformTransactionManager txManager,
                        ObjectProvider<VideoLimits> limits,
                        @Value("${app.material.orphan-asset-age:PT24H}") Duration s3PendingTtl) {
        this.s3PendingTtl = s3PendingTtl;
        this.videos = videos;
        this.titles = titles;
        this.collections = collections;
        this.bunnyConfig = bunnyConfig;
        this.videoServiceConfig = videoServiceConfig;
        this.bunny = bunny;
        this.videoService = videoService;
        this.settings = settings;
        this.bunnyProps = bunnyProps;
        this.videoServiceProps = videoServiceProps;
        this.deletions = deletions;
        this.jdbc = jdbc;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
        this.limits = limits;          // perezoso: quien lo implementa (material) depende a su vez de Videos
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
            if (v.getProvider() == MediaProvider.BUNNY) enqueueRemoteDeletion(v.getExternalId());
            if (v.getProvider() == MediaProvider.VIDEO_SERVICE) enqueueServiceDeletion(v.getExternalId());
            videos.delete(v);
            if (v.getProvider() == MediaProvider.S3) videos.flush();   // antes que el asset, que borra material (Assets#delete)
        });
    }

    /**
     * Encola el borrado en la biblioteca vigente; si Bunny se desconfiguró, en la de la colección de la institución (M-4), que es
     * donde se crearon sus vídeos. La cola lo procesa cuando vuelva a configurarse esa biblioteca. Un external_id que no es un GUID
     * canónico no se encola: no lo creó esta plataforma y una variante (p. ej. en mayúsculas) borraría el vídeo de otra institución.
     */
    private void enqueueRemoteDeletion(String guid) {
        if (!canonicalGuid(guid)) {
            log.warn("external_id de Bunny no canónico ({}): no se encola su borrado remoto", abbreviate(guid));
            return;
        }
        String library = bunnyConfig.current().libraryId();
        if (library.isEmpty()) {
            library = TenantContext.current().flatMap(collections::findById).map(MediaCollection::getLibraryId).orElse("");
        }
        if (library.isEmpty()) {
            // ni biblioteca configurada ni colección conocida: queda rastro para borrarlo a mano
            log.warn("Bunny sin configurar: el vídeo remoto {} no se pudo encolar para borrado", guid);
        } else {
            deletions.enqueue("BUNNY", library, guid);
        }
    }

    /**
     * Spec VIDEO_SERVICE §3.6: borrado remoto encolado en la misma transacción que el borrado de la fila (proyecto vigente, idempotente).
     * Un external_id sin la forma {@code vid_…} no lo creó esta plataforma y no se encola; sin proyecto configurado queda rastro en el log.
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

    // ------------------------------------------------------------------ Bunny Stream (spec §5)

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean bunnyConfigured() { return bunnyConfig.current().isConfigured(); }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean videoServiceConfigured() { return videoServiceConfig.current().isConfigured(); }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RemoteVideo createRemote(String title) {
        BunnyConfig c = bunnyConfig.require();
        String collectionId = ensureCollection(c);
        try {
            return new RemoteVideo(c.libraryId(), bunny.createVideo(c, truncate(title), collectionId), collectionId);
        } catch (BunnyException e) {
            throw providerError(e);
        }
    }

    @Override
    public VideoView registerBunny(RemoteVideo remote, String title, long declaredBytes, UUID createdBy) {
        return view(videos.save(MediaVideo.bunny(UUID.randomUUID(), remote.guid(), truncate(title), declaredBytes, createdBy)));
    }

    @Override
    @Transactional(readOnly = true)
    public TusUpload signUpload(UUID videoId) {
        MediaVideo v = videos.findById(videoId).filter(x -> x.getProvider() == MediaProvider.BUNNY)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));   // un vídeo S3 nunca se firma: 404 aunque Bunny no esté configurado
        // external_id es texto libre en la BD (p. ej. una fila restaurada de un respaldo): si no es un GUID canónico no es un vídeo
        // de Bunny y nunca entra en la firma. "0" + GUID ajeno daría una firma válida para ese GUID con otra caducidad.
        if (!canonicalGuid(v.getExternalId())) throw new DomainException(ErrorCode.NOT_FOUND);
        BunnyConfig c = bunnyConfig.require();
        if (v.getStatus() != VideoStatus.CREATED && v.getStatus() != VideoStatus.UPLOADING) throw new DomainException(ErrorCode.CONFLICT);
        Instant now = Instant.now();
        if (!now.isBefore(v.getCreatedAt().plus(UPLOAD_WINDOW))) {
            throw new DomainException(ErrorCode.CONFLICT).withMessageKey("error.media.upload-window-closed");
        }
        String collectionId = collections.findById(TenantContext.require()).map(MediaCollection::getCollectionId).orElse("");
        Instant cutoff = v.getCreatedAt().plus(UPLOAD_CUTOFF);
        Instant until = now.plus(bunnyProps.uploadSignatureTtl());
        long expire = (until.isAfter(cutoff) ? cutoff : until).getEpochSecond();
        return new TusUpload(c.libraryId(), v.getExternalId(), bunnyProps.tusEndpoint(),
                BunnySignatures.tusSignature(c.libraryId(), c.apiKey(), expire, v.getExternalId()), expire, collectionId);
    }

    @Override
    public void discardRemote(RemoteVideo remote) {
        deletions.enqueue("BUNNY", remote.libraryId(), remote.guid());
    }

    // ------------------------------------------------------------------ servicio de vídeo propio (spec VIDEO_SERVICE §3.3)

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
     * Subidas abandonadas candidatas, de los proveedores configurados: Bunny en CREATED/UPLOADING; VIDEO_SERVICE en CREATED o ya FAILED
     * por subida abandonada (spec VIDEO_SERVICE §3.4).
     */
    @Override
    @Transactional(readOnly = true)
    public List<UUID> staleUploads(Instant before) {
        List<UUID> ids = new ArrayList<>();
        if (bunnyConfig.current().isConfigured()) {
            ids.addAll(videos.idsCreatedBefore(MediaProvider.BUNNY, List.of(VideoStatus.CREATED, VideoStatus.UPLOADING), before));
        }
        if (videoServiceConfig.current().isConfigured()) {
            ids.addAll(jdbc.queryForList("""
                    SELECT id FROM media_video
                     WHERE provider = 'VIDEO_SERVICE' AND created_at < ?
                       AND (status = 'CREATED' OR (status = 'FAILED' AND error = ANY (?)))""",
                    UUID.class, Timestamp.from(before), SERVICE_ABANDONED_ERRORS));
        }
        return ids;
    }

    /**
     * Un candidato cuenta como abandonado si, releído en su proveedor: Bunny lo sigue teniendo sin subir (CREATED/UPLOADING) o ya no
     * lo conoce (404); el servicio de vídeo dice {@code failed}/{@code deleted} por la subida o no lo conoce (404).
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Set<UUID> confirmAbandoned(Collection<UUID> candidates) {
        Set<UUID> confirmed = new LinkedHashSet<>();
        for (UUID id : candidates) {
            refresh(id).ifPresent(r -> {
                VideoStatus st = r.view().status();
                boolean abandoned = r.view().provider() == MediaProvider.VIDEO_SERVICE
                        ? st == VideoStatus.FAILED && serviceAbandonedError(id)
                        : st == VideoStatus.CREATED || st == VideoStatus.UPLOADING || (r.notFound() && st == VideoStatus.FAILED);
                if (abandoned) confirmed.add(id);
            });
        }
        return confirmed;
    }

    private boolean serviceAbandonedError(UUID videoId) {
        String error = tx.execute(s -> videos.findById(videoId).map(MediaVideo::getError).orElse(null));
        return error != null && List.of(SERVICE_ABANDONED_ERRORS).contains(error);
    }

    /**
     * Predicado de «sigue abandonado» por proveedor: Bunny CREATED/UPLOADING, o FAILED porque Bunny ya no lo conoce; VIDEO_SERVICE
     * FAILED por subida abandonada (lo que confirmó {@link #confirmAbandoned}).
     */
    private static final String ABANDONED = """
            id = ? AND ((provider = 'BUNNY' AND (status IN ('CREATED','UPLOADING') OR (status = 'FAILED' AND error = ?)))
                     OR (provider = 'VIDEO_SERVICE' AND status = 'FAILED' AND error = ANY (?)))""";

    /**
     * Bloquea la fila (FOR UPDATE) solo si sigue abandonada ({@link #ABANDONED}, según su proveedor). Quien limpia llama aquí con el
     * curso ya bloqueado (orden curso → vídeo) y antes de quitar el ítem; false = se conserva.
     */
    @Override
    public boolean lockAbandoned(UUID videoId) {
        return !jdbc.queryForList("SELECT id FROM media_video WHERE " + ABANDONED + " FOR UPDATE", UUID.class,
                videoId, NOT_FOUND_ERROR, SERVICE_ABANDONED_ERRORS).isEmpty();
    }

    /** DELETE condicional (mismo predicado que {@link #lockAbandoned}) y borrado remoto encolado en su proveedor; false si ya no estaba abandonado. */
    @Override
    public boolean deleteAbandoned(UUID videoId) {
        List<Map.Entry<String, String>> removed = jdbc.query("DELETE FROM media_video WHERE " + ABANDONED + " RETURNING provider, external_id",
                (rs, i) -> Map.entry(rs.getString(1), rs.getString(2)), videoId, NOT_FOUND_ERROR, SERVICE_ABANDONED_ERRORS);
        for (Map.Entry<String, String> r : removed) {
            if (MediaProvider.VIDEO_SERVICE.name().equals(r.getKey())) enqueueServiceDeletion(r.getValue());
            else enqueueRemoteDeletion(r.getValue());
        }
        return !removed.isEmpty();
    }

    /**
     * GET a Bunny fuera de toda transacción; después, bajo {@code FOR UPDATE} de la fila, se aplica solo el estado de la API (el del
     * webhook nunca se mira). 404 → FAILED con {@code bunny-not-found}, salvo un READY (terminal: nunca se degrada). Un external_id
     * que no es un GUID canónico se trata como un 404 sin llamar a Bunny.
     * {@link VideoStatusChanged} sale únicamente si cambió el estado (no el progreso), así que avisos repetidos no tienen efecto.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<VideoView> refreshFromProvider(UUID videoId) {
        return refresh(videoId).map(Refreshed::view);
    }

    /** Resultado de una relectura: la vista tras aplicarla y si Bunny respondió 404. */
    private record Refreshed(VideoView view, boolean notFound) { }

    /** Proveedor e id remoto de una fila, leídos en una transacción corta. */
    private record Target(MediaProvider provider, String externalId) { }

    private Optional<Refreshed> refresh(UUID videoId) {
        Target target = tx.execute(s -> videos.findById(videoId).map(v -> new Target(v.getProvider(), v.getExternalId())).orElse(null));
        if (target == null) return Optional.empty();
        return switch (target.provider()) {
            case BUNNY -> refreshBunny(videoId, target.externalId());
            case VIDEO_SERVICE -> refreshVideoService(videoId, target.externalId());
            default -> Optional.empty();
        };
    }

    private Optional<Refreshed> refreshBunny(UUID videoId, String guid) {
        BunnyConfig c = bunnyConfig.current();
        if (!c.isConfigured()) return Optional.empty();
        Optional<BunnyVideo> remote;
        if (!canonicalGuid(guid)) {
            remote = Optional.empty();                              // no es un vídeo de Bunny: como un 404, sin preguntar
        } else {
            try {
                remote = bunny.getVideo(c, guid);                   // fuera de toda transacción
            } catch (BunnyException e) {
                log.info("No se pudo leer el vídeo …{} en Bunny: {}", guid.substring(Math.max(0, guid.length() - 8)), e.getMessage());
                return Optional.empty();
            }
        }
        return tx.execute(s -> videos.lockById(videoId).map(v -> {
            // el external_id cambió entre la lectura y el bloqueo (restauración): lo leído no es de esta fila
            if (v.getProvider() != MediaProvider.BUNNY || !guid.equals(v.getExternalId())) return new Refreshed(view(v), false);
            VideoStatus before = v.getStatus();
            boolean changed = remote.map(r -> applyRemote(v, r, c)).orElseGet(() -> v.markFailed(NOT_FOUND_ERROR));
            if (changed && v.getStatus() != before) events.publishEvent(new VideoStatusChanged(v.getId(), v.getStatus()));
            return new Refreshed(view(v), remote.isEmpty());
        }));
    }

    /**
     * Spec VIDEO_SERVICE §3.4: {@code GET /v1/videos/<id>} fuera de toda transacción y, bajo {@code FOR UPDATE} de la fila, la vista de
     * la API (estado y análisis; nunca lo que dijo un webhook). 404 (o un id sin la forma {@code vid_…}, sin preguntar) → FAILED con
     * {@code remote-not-found}, salvo un READY. Si el servicio no responde no cambia nada y la relectura queda para el sondeo.
     */
    private Optional<Refreshed> refreshVideoService(UUID videoId, String externalId) {
        VideoServiceConfig c = videoServiceConfig.current();
        if (!c.isConfigured()) return Optional.empty();
        Optional<RemoteView> remote;
        if (!serviceId(externalId)) {
            remote = Optional.empty();
        } else {
            try {
                remote = readServiceVideo(c, externalId);                     // fuera de toda transacción
            } catch (VideoServiceException e) {
                log.info("No se pudo leer el vídeo …{} en el servicio de vídeo: {} {}",
                        externalId.substring(Math.max(0, externalId.length() - 8)), e.status(), e.code());
                return Optional.empty();
            }
        }
        return tx.execute(s -> videos.lockById(videoId).map(v -> {
            // el external_id cambió entre la lectura y el bloqueo (restauración): lo leído no es de esta fila
            if (v.getProvider() != MediaProvider.VIDEO_SERVICE || !externalId.equals(v.getExternalId())) return new Refreshed(view(v), false);
            VideoStatus before = v.getStatus();
            boolean changed = remote.map(r -> applyServiceRemote(v, r)).orElseGet(() -> v.markFailed(REMOTE_NOT_FOUND));
            if (changed && v.getStatus() != before) events.publishEvent(new VideoStatusChanged(v.getId(), v.getStatus()));
            return new Refreshed(view(v), remote.isEmpty());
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

    /** Solo para vídeos READY y con clave de token; la firma dura {@code playbackTtl} (15 min) y nunca sale la clave. */
    @Override
    @Transactional(readOnly = true)
    public PlaybackUrl playbackUrl(UUID videoId) {
        MediaVideo v = videos.findById(videoId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.getProvider() == MediaProvider.S3) throw new DomainException(ErrorCode.NOT_FOUND);   // la firma material (Assets)
        if (v.getProvider() == MediaProvider.YOUTUBE) return new PlaybackUrl(new YouTubeLink(v.getExternalId()).embedUrl(), PlaybackUrl.YOUTUBE, null, null, null);
        if (v.getProvider() == MediaProvider.VIDEO_SERVICE) return videoServicePlayback(v);
        // el token concatena clave, vídeo y caducidad sin separador: GUID ajeno + "1" valdría para ese GUID con otra caducidad
        if (!canonicalGuid(v.getExternalId())) throw new DomainException(ErrorCode.NOT_FOUND);
        if (v.getStatus() != VideoStatus.READY) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
        BunnyConfig c = bunnyConfig.current();
        if (!c.canSignPlayback()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        Instant expiresAt = Instant.now().plus(bunnyProps.playbackTtl()).truncatedTo(ChronoUnit.SECONDS);
        long expires = expiresAt.getEpochSecond();
        String token = BunnySignatures.playbackToken(c.tokenKey(), v.getExternalId(), expires);
        return new PlaybackUrl(bunnyProps.playerBaseUrl() + "/" + c.libraryId() + "/" + v.getExternalId()
                + "?token=" + token + "&expires=" + expires, PlaybackUrl.BUNNY, null, null, expiresAt);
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

    /**
     * Aviso de Bunny ya verificado (el webhook llega sin institución): localiza la institución del vídeo con media_video_tenant
     * (SECURITY DEFINER + política definer_lookup, V12) y relee el estado por API dentro de su contexto. Un GUID desconocido no
     * hace nada y no se distingue hacia fuera. M-1: no se relee un vídeo READY (terminal) ni uno releído hace menos de
     * {@link #WEBHOOK_DEBOUNCE}, así que avisos repetidos o reenviados no multiplican las llamadas a Bunny; lo que se salte lo
     * recoge el sondeo (poll-min-age). Un vídeo aún CREATED (Bunny no ha informado de nada) siempre se relee: su updated_at es el de
     * la creación y el primer aviso tras una subida corta llega antes de 10 s.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onBunnyWebhook(String guid) {
        UUID tenant = jdbc.queryForObject("SELECT media_video_tenant(?)", UUID.class, guid);
        if (tenant == null) return;
        TenantContext.runAs(tenant, () -> {
            Instant now = Instant.now();
            UUID videoId = tx.execute(s -> videos.findByProviderAndExternalId(MediaProvider.BUNNY, guid)
                    .filter(v -> !recentlyRead(v, now)).map(MediaVideo::getId).orElse(null));
            if (videoId != null) refreshFromProvider(videoId);
        });
    }

    static final Duration WEBHOOK_DEBOUNCE = Duration.ofSeconds(10);

    private static boolean recentlyRead(MediaVideo v, Instant now) {
        if (v.getStatus() == VideoStatus.READY) return true;
        return v.getStatus() != VideoStatus.CREATED && v.getUpdatedAt().isAfter(now.minus(WEBHOOK_DEBOUNCE));
    }

    /**
     * Solo el estado de la API (spec §5); un código desconocido no cambia nada. Con PROCESSING/READY y el tamaño ya conocido, si
     * supera con mucho lo permitido (I-1) el vídeo queda FAILED ({@code over-quota}) y se encola su borrado en la biblioteca de la
     * que se acaba de leer.
     */
    private boolean applyRemote(MediaVideo v, BunnyVideo r, BunnyConfig c) {
        Optional<VideoStatus> next = BunnyStatus.fromApi(r.status());
        if (next.isEmpty()) return false;
        if ((next.get() == VideoStatus.PROCESSING || next.get() == VideoStatus.READY) && overQuota(v, r.storageSize())) {
            if (!v.markOverQuota()) return false;
            deletions.enqueue("BUNNY", c.libraryId(), v.getExternalId());
            log.warn("Vídeo {} marcado FAILED (over-quota): Bunny informa {} bytes, declarados {}; borrado remoto encolado",
                    v.getId(), r.storageSize(), v.getDeclaredSizeBytes());
            return true;
        }
        String thumb = c.cdnHost().isEmpty() || !THUMBNAIL.matcher(r.thumbnailFileName()).matches() ? null
                : "https://" + c.cdnHost() + "/" + v.getExternalId() + "/" + r.thumbnailFileName();
        return v.applyRemote(next.get(), r.encodeProgress(), r.length(), r.storageSize(), thumb);
    }

    /** I-1: más de 3 × lo declarado + 100 MiB, o más de 3 × el máximo por vídeo efectivo de la institución. */
    private boolean overQuota(MediaVideo v, long storageSize) {
        if (storageSize <= 0) return false;
        Long declared = v.getDeclaredSizeBytes();
        if (declared != null && storageSize > saturatedAdd(saturatedTimes(declared, OVER_QUOTA_FACTOR), OVER_QUOTA_SLACK_BYTES)) return true;
        VideoLimits l = limits.getIfAvailable();
        return l != null && storageSize > saturatedTimes(l.maxVideoBytes(), OVER_QUOTA_FACTOR);
    }

    private static long saturatedTimes(long a, long factor) { return a > Long.MAX_VALUE / factor ? Long.MAX_VALUE : a * factor; }

    private static long saturatedAdd(long a, long b) { return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b; }

    /**
     * M-3 (portal, sin institución): ¿hay alguna institución con vídeos de Bunny cuya colección está en una biblioteca distinta de
     * {@code libraryId}? Recorre las instituciones (media_video y media_collection tienen RLS forzada) con una transacción corta en
     * el contexto de cada una. Una institución sin colección conocida (p. ej. filas restauradas de un respaldo) no cuenta.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean hasVideosOutsideLibrary(String libraryId) {
        for (UUID tenant : jdbc.queryForList("SELECT id FROM tenant ORDER BY id", UUID.class)) {
            Boolean found = TenantContext.runAs(tenant, () -> tx.execute(s -> jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM media_collection c
                                    WHERE c.tenant_id = ? AND c.library_id <> ?
                                      AND EXISTS (SELECT 1 FROM media_video v WHERE v.tenant_id = c.tenant_id AND v.provider = 'BUNNY'))""",
                    Boolean.class, tenant, libraryId)));
            if (Boolean.TRUE.equals(found)) return true;
        }
        return false;
    }

    /**
     * ¿Hay algún vídeo VIDEO_SERVICE en alguna institución? (portal, sin institución): impide cambiar de proyecto del servicio, cuyos ids van
     * en los tokens de reproducción. Recorre las instituciones (media_video tiene RLS forzada) con una transacción corta en cada una.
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

    /** Colección de la institución en la biblioteca vigente; se crea una sola vez, bajo bloqueo asesor por institución. */
    private String ensureCollection(BunnyConfig c) {
        UUID tenant = TenantContext.require();
        String known = tx.execute(s -> collections.findById(tenant).filter(m -> m.getLibraryId().equals(c.libraryId()))
                .map(MediaCollection::getCollectionId).orElse(null));
        if (known != null) return known;
        return tx.execute(s -> {
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null, "media-collection:" + tenant);
            MediaCollection m = collections.findById(tenant).orElseGet(() -> new MediaCollection(tenant));
            if (c.libraryId().equals(m.getLibraryId())) return m.getCollectionId();
            try {
                m.assign(c.libraryId(), bunny.createCollection(c, "tenant-" + tenant));
            } catch (BunnyException e) {
                throw providerError(e);
            }
            collections.save(m);
            return m.getCollectionId();
        });
    }

    private static DomainException providerError(BunnyException e) {
        log.warn("Bunny Stream falló: {}", e.getMessage());
        return new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, e.status());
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
