package cloud.aulasvirtuales.lms.media;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: Videos
 *
 * API del módulo media: YouTube, Bunny Stream y el servicio de vídeo propio (subida TUS firmada, subida directa a bucket, cuota de
 * vídeo y borrado remoto). Los vídeos S3 los registra este módulo pero su URL la firma {@link cloud.aulasvirtuales.lms.storage.Assets}.
 *
 * Los métodos que llaman a un proveedor externo (crear, completar, refrescar) se ejecutan sin transacción: no se retiene una conexión
 * mientras se espera a la API remota.
 */
public interface Videos {

    /**
     * Function: parseYouTube
     *
     * Valida el enlace (hosts youtube.com, www., m., youtu.be; id de 11 caracteres).
     *
     * Parameters:
     *
     *    url - Enlace pegado por el docente.
     *
     * Throws:
     *
     *    422 LINK_INVALID si no es un enlace de YouTube válido.
     */
    YouTubeLink parseYouTube(String url);

    /**
     * Function: youTubeTitle
     *
     * Título por oEmbed (sin transacción, 3 s como máximo) o {@code "Vídeo de YouTube"} si no se puede obtener.
     */
    String youTubeTitle(YouTubeLink link);

    /**
     * Function: createYouTube
     *
     * Registra un vídeo de YouTube (READY, sin cuota). Título en blanco = título por defecto.
     */
    VideoView createYouTube(YouTubeLink link, String title, UUID createdBy);

    /**
     * Function: find
     *
     * Vista de un vídeo de la institución actual; vacío si no existe.
     */
    Optional<VideoView> find(UUID videoId);

    /**
     * Function: findByAsset
     *
     * El vídeo S3 que usa ese asset (a lo sumo uno: índice único {@code media_video_asset_uq}); vacío si ninguno.
     */
    Optional<VideoView> findByAsset(UUID assetId);

    /**
     * Function: findAll
     *
     * Vistas de varios vídeos por id, en un mapa.
     */
    Map<UUID, VideoView> findAll(Collection<UUID> videoIds);

    /**
     * Function: delete
     *
     * Borra el registro; si es de Bunny o del servicio de vídeo, encola el borrado remoto en la misma transacción (no espera al
     * proveedor).
     */
    void delete(UUID videoId);

    /**
     * Function: bunnyConfigured
     *
     * ¿Hay biblioteca y clave API de Bunny? Sin ellas los docentes siguen con archivos, enlaces y YouTube.
     */
    boolean bunnyConfigured();

    /**
     * Function: videoServiceConfigured
     *
     * ¿Está configurado el servicio de vídeo (URL, proyecto, clave y secretos)? Sin él, VIDEO_SERVICE no es un destino posible.
     */
    boolean videoServiceConfigured();

    /**
     * Function: createRemote
     *
     * Crea el vídeo en Bunny (y la colección de la institución si aún no existe). Sin transacción.
     *
     * Throws:
     *
     *    409 MEDIA_NOT_CONFIGURED si Bunny no está configurado; 502 MEDIA_PROVIDER_ERROR si el proveedor falla.
     */
    RemoteVideo createRemote(String title);

    /**
     * Function: registerBunny
     *
     * Registra un vídeo ya creado en Bunny (CREATED) reservando {@code declaredBytes} de cuota hasta que Bunny dé su tamaño real.
     */
    VideoView registerBunny(RemoteVideo remote, String title, long declaredBytes, UUID createdBy);

    /**
     * Function: signUpload
     *
     * Firma TUS de 24 h (también para renovar).
     *
     * Throws:
     *
     *    404 si no es un vídeo de Bunny de la institución; 409 si ya no espera subida.
     */
    TusUpload signUpload(UUID videoId);

    /**
     * Function: discardRemote
     *
     * Encola el borrado en Bunny de un vídeo que no llegó a registrarse; nunca bloquea.
     */
    void discardRemote(RemoteVideo remote);

    /**
     * Function: createRemoteUpload
     *
     * Crea el vídeo en el servicio de vídeo con subida directa ({@code POST /v1/videos}, spec VIDEO_SERVICE 2.2). Sin transacción.
     *
     * {@code externalId} = {@code videoId} (será {@code media_video.id}) y {@code collection} = institución. Pide análisis si está
     * activado y, si el servicio lo rechaza (403/501), repite una vez sin él. {@code contentType} ya viene en minúsculas.
     *
     * Throws:
     *
     *    409 MEDIA_NOT_CONFIGURED; 502 MEDIA_PROVIDER_ERROR.
     */
    RemoteUpload createRemoteUpload(UUID videoId, UUID tenantId, UUID itemId, String title, String filename, long sizeBytes, String contentType,
                                    Integer durationSeconds);

    /**
     * Function: registerVideoService
     *
     * Registra (CREATED) un vídeo ya creado en el servicio, con el id que se le dio al crearlo, reservando {@code declaredBytes} de
     * cuota.
     */
    VideoView registerVideoService(UUID videoId, RemoteUpload remote, String title, long declaredBytes, UUID createdBy);

    /**
     * Function: discardRemoteUpload
     *
     * Borra en el servicio (con sus archivos) un vídeo que no llegó a registrarse. Sin transacción; de mejor esfuerzo: nunca lanza.
     */
    void discardRemoteUpload(RemoteUpload remote);

    /**
     * Function: completeVideoServiceUpload
     *
     * Cierra la subida en el servicio (sin transacción durante la llamada) y aplica el resultado bajo bloqueo de la fila: 202/200 pasan
     * a PROCESSING/READY; los fallos finales (tamaño, caducidad, sin reserva, 404) pasan a FAILED con el código del servicio. Avisa
     * con {@link VideoStatusChanged} si el estado cambia.
     *
     * Throws:
     *
     *    404 si no es un vídeo VIDEO_SERVICE de la institución; 409 VIDEO_UPLOAD_NOT_VISIBLE si el objeto aún no está en el bucket
     *    (sin cambios); 502 MEDIA_PROVIDER_ERROR si falla la configuración o la capacidad del servicio (sin cambios).
     */
    VideoView completeVideoServiceUpload(UUID videoId, Integer durationSeconds);

    /**
     * Function: renewVideoServiceUpload
     *
     * URL de subida nueva para el mismo objeto (la reserva no cambia).
     *
     * Throws:
     *
     *    404 si no es un vídeo VIDEO_SERVICE de la institución; 409 VIDEO_UPLOAD_NOT_PENDING si ya no espera subida; 410
     *    VIDEO_UPLOAD_EXPIRED (y queda FAILED) si la reserva caducó.
     */
    UploadGrant renewVideoServiceUpload(UUID videoId);

    /**
     * Function: videoBytesInUse
     *
     * Bytes de vídeo de la institución actual (S3 + Bunny): real de los READY + declarado de los pendientes (S3: solo las últimas
     * 24 h).
     */
    long videoBytesInUse();

    /**
     * Function: registerS3
     *
     * Registra un vídeo que el navegador sube directo a S3/R2 (CREATED) reservando {@code declaredBytes} de cuota durante 24 h.
     */
    VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy);

    /**
     * Function: markS3Ready
     *
     * El objeto ya está en S3 con su tamaño comprobado: pasa a READY al instante. Avisa con {@link VideoStatusChanged} si el estado
     * cambia.
     *
     * Parameters:
     *
     *    durationSeconds - Opcional; duración leída en el navegador al preparar el vídeo.
     *
     * Throws:
     *
     *    404 si no es un vídeo S3 de la institución.
     */
    VideoView markS3Ready(UUID videoId, long sizeBytes, Integer durationSeconds);

    /**
     * Function: staleS3Uploads
     *
     * Vídeos S3 aún CREATED creados antes de {@code before} (subidas nunca completadas).
     */
    List<UUID> staleS3Uploads(Instant before);

    /**
     * Function: staleUploads
     *
     * Subidas abandonadas creadas antes de {@code before}, de los proveedores configurados: Bunny CREATED/UPLOADING; servicio de vídeo
     * CREATED o FAILED por reserva caducada.
     */
    List<UUID> staleUploads(Instant before);

    /**
     * Function: confirmAbandoned
     *
     * Antes de limpiar subidas abandonadas: relee cada candidato en su proveedor ({@link #refreshFromProvider}, sin transacción) y
     * devuelve los que Bunny sigue viendo en CREATED/UPLOADING o ya no conoce (404), y los que el servicio de vídeo da por fallidos o
     * borrados por la subida (o no conoce). Si la API no responde, el candidato se omite.
     */
    Set<UUID> confirmAbandoned(Collection<UUID> candidates);

    /**
     * Function: lockAbandoned
     *
     * Con el curso ya bloqueado: bloquea la fila si sigue abandonada (CREATED/UPLOADING o FAILED por 404).
     *
     * Returns:
     *
     *    {@code false} si se conserva.
     */
    boolean lockAbandoned(UUID videoId);

    /**
     * Function: deleteAbandoned
     *
     * DELETE condicional de un vídeo abandonado (tras quitar sus ítems) y borrado remoto encolado.
     *
     * Returns:
     *
     *    {@code false} si ya no estaba abandonado.
     */
    boolean deleteAbandoned(UUID videoId);

    /**
     * Function: refreshFromProvider
     *
     * Relee el estado en la API de su proveedor, Bunny o servicio de vídeo (sin transacción durante la llamada), y publica
     * {@link VideoStatusChanged} si cambió. Solo cuenta el estado de la API; 404 pasa a FAILED ({@code bunny-not-found} /
     * {@code remote-not-found}). Un vídeo READY nunca se degrada.
     *
     * Returns:
     *
     *    Vacío si su proveedor no está configurado, el vídeo no es remoto o la API no respondió.
     */
    Optional<VideoView> refreshFromProvider(UUID videoId);

    /**
     * Function: requestAnalysis
     *
     * Pide (o repite, con {@code reanalyze}) el análisis del vídeo en el servicio de vídeo. Guarda el arev y el estado devueltos; el
     * sondeo y el webhook siguen desde ahí.
     *
     * Throws:
     *
     *    VIDEO_NOT_READY si el vídeo no es VIDEO_SERVICE o no está en READY.
     */
    AnalysisRequested requestAnalysis(UUID videoId, boolean reanalyze);

    /**
     * Function: playbackUrl
     *
     * URL de reproducción según el proveedor: Bunny firmada 15 min (409 VIDEO_NOT_READY / MEDIA_NOT_CONFIGURED), YouTube sin cookies o
     * el servicio de vídeo (PROCESSING o READY, token local, sin llamada HTTP). Un vídeo S3 da 404: su URL la firma {@code material}
     * con {@code Assets}.
     */
    PlaybackUrl playbackUrl(UUID videoId);

    /**
     * Function: posterUrls
     *
     * URL firmada del {@code poster.jpg} de cada vídeo del servicio en READY (el resto se omite: otros proveedores, otros estados, ids
     * desconocidos). Firma local, sin llamada de red y con una sola lectura de la configuración; servicio sin configurar devuelve
     * vacío. La URL es estable dentro de una hora (caduca a la hora siguiente más {@code poster-validity}).
     *
     * El token autoriza todos los recursos del vídeo: quien llama decide a quién se lo entrega y no debe registrarlo.
     */
    Map<UUID, String> posterUrls(Collection<UUID> videoIds);
}
