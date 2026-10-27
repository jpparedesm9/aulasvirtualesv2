package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.PlaybackUrl;
import cloud.aulasvirtuales.lms.media.RemoteVideo;
import cloud.aulasvirtuales.lms.media.TusUpload;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoLimits;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaCollection;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaCollectionRepository;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaVideoRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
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
    private final BunnyProperties bunnyProps;
    private final RemoteDeletions deletions;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final ObjectProvider<VideoLimits> limits;
    /** Plazo en que un vídeo S3 sin completar cuenta en la cuota: el mismo de la limpieza (app.material.orphan-asset-age), ni antes ni después. */
    private final Duration s3PendingTtl;

    public MediaService(MediaVideoRepository videos, YouTubeTitles titles, MediaCollectionRepository collections, BunnyConfigProvider bunnyConfig,
                        VideoServiceConfigProvider videoServiceConfig, BunnyHttpClient bunny, BunnyProperties bunnyProps, RemoteDeletions deletions,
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
        this.bunnyProps = bunnyProps;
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

    @Override
    @Transactional(readOnly = true)
    public List<UUID> staleUploads(Instant before) {
        return videos.idsCreatedBefore(MediaProvider.BUNNY, List.of(VideoStatus.CREATED, VideoStatus.UPLOADING), before);
    }

    /** Un candidato cuenta como abandonado si Bunny lo sigue teniendo sin subir (CREATED/UPLOADING) o ya no lo conoce (404). */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Set<UUID> confirmAbandoned(Collection<UUID> candidates) {
        Set<UUID> confirmed = new LinkedHashSet<>();
        for (UUID id : candidates) {
            refresh(id).ifPresent(r -> {
                VideoStatus st = r.view().status();
                if (st == VideoStatus.CREATED || st == VideoStatus.UPLOADING || (r.notFound() && st == VideoStatus.FAILED)) confirmed.add(id);
            });
        }
        return confirmed;
    }

    /**
     * Bloquea la fila (FOR UPDATE) solo si sigue abandonada: CREATED/UPLOADING, o FAILED porque Bunny ya no la conoce. Quien limpia
     * llama aquí con el curso ya bloqueado (orden curso → vídeo) y antes de quitar el ítem; false = se conserva.
     */
    @Override
    public boolean lockAbandoned(UUID videoId) {
        return !jdbc.queryForList("""
                SELECT id FROM media_video
                 WHERE id = ? AND provider = 'BUNNY'
                   AND (status IN ('CREATED','UPLOADING') OR (status = 'FAILED' AND error = ?))
                   FOR UPDATE""", UUID.class, videoId, NOT_FOUND_ERROR).isEmpty();
    }

    /** DELETE condicional (mismo predicado que {@link #lockAbandoned}) y borrado remoto encolado; false si ya no estaba abandonado. */
    @Override
    public boolean deleteAbandoned(UUID videoId) {
        List<String> guids = jdbc.queryForList("""
                DELETE FROM media_video
                 WHERE id = ? AND provider = 'BUNNY'
                   AND (status IN ('CREATED','UPLOADING') OR (status = 'FAILED' AND error = ?))
                RETURNING external_id""", String.class, videoId, NOT_FOUND_ERROR);
        guids.forEach(this::enqueueRemoteDeletion);
        return !guids.isEmpty();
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

    private Optional<Refreshed> refresh(UUID videoId) {
        BunnyConfig c = bunnyConfig.current();
        if (!c.isConfigured()) return Optional.empty();
        String guid = tx.execute(s -> videos.findById(videoId).filter(v -> v.getProvider() == MediaProvider.BUNNY)
                .map(MediaVideo::getExternalId).orElse(null));
        if (guid == null) return Optional.empty();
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
            if (!guid.equals(v.getExternalId())) return new Refreshed(view(v), false);
            VideoStatus before = v.getStatus();
            boolean changed = remote.map(r -> applyRemote(v, r, c)).orElseGet(() -> v.markFailed(NOT_FOUND_ERROR));
            if (changed && v.getStatus() != before) events.publishEvent(new VideoStatusChanged(v.getId(), v.getStatus()));
            return new Refreshed(view(v), remote.isEmpty());
        }));
    }

    /** Solo para vídeos READY y con clave de token; la firma dura {@code playbackTtl} (15 min) y nunca sale la clave. */
    @Override
    @Transactional(readOnly = true)
    public PlaybackUrl playbackUrl(UUID videoId) {
        MediaVideo v = videos.findById(videoId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.getProvider() == MediaProvider.S3) throw new DomainException(ErrorCode.NOT_FOUND);   // la firma material (Assets)
        if (v.getProvider() == MediaProvider.YOUTUBE) return new PlaybackUrl(new YouTubeLink(v.getExternalId()).embedUrl(), null);
        // el token concatena clave, vídeo y caducidad sin separador: GUID ajeno + "1" valdría para ese GUID con otra caducidad
        if (!canonicalGuid(v.getExternalId())) throw new DomainException(ErrorCode.NOT_FOUND);
        if (v.getStatus() != VideoStatus.READY) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
        BunnyConfig c = bunnyConfig.current();
        if (!c.canSignPlayback()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        Instant expiresAt = Instant.now().plus(bunnyProps.playbackTtl()).truncatedTo(ChronoUnit.SECONDS);
        long expires = expiresAt.getEpochSecond();
        String token = BunnySignatures.playbackToken(c.tokenKey(), v.getExternalId(), expires);
        return new PlaybackUrl(bunnyProps.playerBaseUrl() + "/" + c.libraryId() + "/" + v.getExternalId()
                + "?token=" + token + "&expires=" + expires, expiresAt);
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
                v.getSizeBytes(), v.getThumbnailUrl(), embed, v.getAssetId());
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
