package cloud.aulasvirtuales.lms.media;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** API del módulo media: YouTube y Bunny Stream (subida TUS firmada, cuota de vídeo y borrado remoto). */
public interface Videos {
    /** Valida el enlace (hosts youtube.com, www., m., youtu.be; id de 11 caracteres). 422 LINK_INVALID si no lo es. */
    YouTubeLink parseYouTube(String url);
    /** Título por oEmbed (sin transacción, ≤ 3 s) o {@code "Vídeo de YouTube"} si no se puede obtener. */
    String youTubeTitle(YouTubeLink link);
    /** Registra un vídeo de YouTube (READY, sin cuota). Título en blanco = título por defecto. */
    VideoView createYouTube(YouTubeLink link, String title, UUID createdBy);
    Optional<VideoView> find(UUID videoId);
    /** El vídeo S3 que usa ese asset (a lo sumo uno: índice único {@code media_video_asset_uq}); vacío si ninguno. */
    Optional<VideoView> findByAsset(UUID assetId);
    Map<UUID, VideoView> findAll(Collection<UUID> videoIds);
    /** Borra el registro; si es de Bunny o del servicio de vídeo, encola el borrado remoto en la misma transacción (no espera al proveedor). */
    void delete(UUID videoId);

    /** ¿Hay biblioteca y clave API de Bunny? Sin ellas los docentes siguen con archivos, enlaces y YouTube. */
    boolean bunnyConfigured();
    /** ¿Está configurado el servicio de vídeo (URL, proyecto, clave y secretos)? Sin él, VIDEO_SERVICE no es un destino posible. */
    boolean videoServiceConfigured();
    /** Crea el vídeo en Bunny (y la colección de la institución si aún no existe). Sin transacción. 409 MEDIA_NOT_CONFIGURED, 502 MEDIA_PROVIDER_ERROR. */
    RemoteVideo createRemote(String title);
    /** Registra un vídeo ya creado en Bunny (CREATED) reservando {@code declaredBytes} de cuota hasta que Bunny dé su tamaño real. */
    VideoView registerBunny(RemoteVideo remote, String title, long declaredBytes, UUID createdBy);
    /** Firma TUS de 24 h (también para renovar). 404 si no es un vídeo de Bunny de la institución; 409 si ya no espera subida. */
    TusUpload signUpload(UUID videoId);
    /** Encola el borrado en Bunny de un vídeo que no llegó a registrarse; nunca bloquea. */
    void discardRemote(RemoteVideo remote);
    /**
     * Crea el vídeo en el servicio de vídeo con subida directa ({@code POST /v1/videos}, spec VIDEO_SERVICE §2.2). Sin transacción.
     * {@code externalId} = {@code videoId} (será {@code media_video.id}), {@code collection} = institución; pide análisis si está activado y,
     * si el servicio lo rechaza (403/501), repite una vez sin él. {@code contentType} ya en minúsculas. 409 MEDIA_NOT_CONFIGURED,
     * 502 MEDIA_PROVIDER_ERROR.
     */
    RemoteUpload createRemoteUpload(UUID videoId, UUID tenantId, UUID itemId, String title, String filename, long sizeBytes, String contentType,
                                    Integer durationSeconds);
    /** Registra (CREATED) un vídeo ya creado en el servicio, con el id que se le dio al crearlo, reservando {@code declaredBytes} de cuota. */
    VideoView registerVideoService(UUID videoId, RemoteUpload remote, String title, long declaredBytes, UUID createdBy);
    /** Borra en el servicio (con sus archivos) un vídeo que no llegó a registrarse. Sin transacción; de mejor esfuerzo: nunca lanza. */
    void discardRemoteUpload(RemoteUpload remote);
    /**
     * Cierra la subida en el servicio (sin transacción durante la llamada) y aplica el resultado bajo bloqueo de la fila: 202/200 →
     * PROCESSING/READY; fallos finales (tamaño, caducidad, sin reserva, 404) → FAILED con el código del servicio. 404 si no es un vídeo
     * VIDEO_SERVICE de la institución; 409 VIDEO_UPLOAD_NOT_VISIBLE si el objeto aún no está en el bucket (sin cambios); 502
     * MEDIA_PROVIDER_ERROR si falla la configuración o la capacidad del servicio (sin cambios). Avisa con VideoStatusChanged si cambia.
     */
    VideoView completeVideoServiceUpload(UUID videoId, Integer durationSeconds);
    /**
     * URL de subida nueva para el mismo objeto (la reserva no cambia). 404 si no es un vídeo VIDEO_SERVICE de la institución; 409
     * VIDEO_UPLOAD_NOT_PENDING si ya no espera subida; 410 VIDEO_UPLOAD_EXPIRED (y FAILED) si la reserva caducó.
     */
    UploadGrant renewVideoServiceUpload(UUID videoId);

    /** Bytes de vídeo de la institución actual (S3 + Bunny): real de los READY + declarado de los pendientes (S3: solo las últimas 24 h). */
    long videoBytesInUse();

    /** Registra un vídeo que el navegador sube directo a S3/R2 (CREATED) reservando {@code declaredBytes} de cuota durante 24 h. */
    VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy);
    /**
     * El objeto ya está en S3 con su tamaño comprobado: READY al instante. 404 si no es un vídeo S3 de la institución. Avisa con
     * VideoStatusChanged si cambia. {@code durationSeconds} (opcional) es la duración leída en el navegador al preparar el vídeo.
     */
    VideoView markS3Ready(UUID videoId, long sizeBytes, Integer durationSeconds);
    /** Vídeos S3 aún CREATED creados antes de {@code before} (subidas nunca completadas). */
    List<UUID> staleS3Uploads(Instant before);
    /** Subidas abandonadas creadas antes de {@code before}, de los proveedores configurados: Bunny CREATED/UPLOADING; servicio de vídeo CREATED o FAILED por reserva caducada. */
    List<UUID> staleUploads(Instant before);
    /**
     * Antes de limpiar subidas abandonadas: relee cada candidato en su proveedor ({@link #refreshFromProvider}, sin transacción) y
     * devuelve los que Bunny sigue viendo en CREATED/UPLOADING o ya no conoce (404), y los que el servicio de vídeo da por fallidos o
     * borrados por la subida (o no conoce). Si la API no responde, el candidato se omite.
     */
    Set<UUID> confirmAbandoned(Collection<UUID> candidates);
    /** Con el curso ya bloqueado: bloquea la fila si sigue abandonada (CREATED/UPLOADING o FAILED por 404). False = se conserva. */
    boolean lockAbandoned(UUID videoId);
    /** DELETE condicional de un vídeo abandonado (tras quitar sus ítems) y borrado remoto encolado. False si ya no lo estaba. */
    boolean deleteAbandoned(UUID videoId);
    /**
     * Relee el estado en la API de su proveedor, Bunny o servicio de vídeo (sin transacción durante la llamada), y publica
     * {@link VideoStatusChanged} si cambió. Solo cuenta el estado de la API; 404 → FAILED ({@code bunny-not-found} /
     * {@code remote-not-found}). Un vídeo READY nunca se degrada. Vacío si su proveedor no está configurado, el vídeo no es remoto o
     * la API no respondió.
     */
    Optional<VideoView> refreshFromProvider(UUID videoId);

    /**
     * Pide (o repite, con {@code reanalyze}) el análisis del vídeo en el servicio de vídeo. Solo vídeos VIDEO_SERVICE en READY (otro
     * proveedor o estado → VIDEO_NOT_READY). Guarda el arev y el estado devueltos; el sondeo y el webhook siguen desde ahí.
     */
    AnalysisRequested requestAnalysis(UUID videoId, boolean reanalyze);

    /** URL de reproducción: Bunny firmada 15 min (409 VIDEO_NOT_READY / MEDIA_NOT_CONFIGURED), YouTube sin cookies o el servicio de vídeo (PROCESSING|READY, token local, sin llamada HTTP). Un vídeo S3 da 404: su URL la firma `material` con `Assets`. */
    PlaybackUrl playbackUrl(UUID videoId);

    /**
     * URL firmada del {@code poster.jpg} de cada vídeo del servicio en READY (el resto se omite: otros proveedores, otros estados, ids
     * desconocidos). Firma local, sin llamada de red y con una sola lectura de la configuración; servicio sin configurar → vacío. La URL
     * es estable dentro de una hora (caduca a la hora siguiente más {@code poster-validity}). El token autoriza todos los recursos del
     * vídeo: quien llama decide a quién se lo entrega y no debe registrarlo.
     */
    Map<UUID, String> posterUrls(Collection<UUID> videoIds);
}
