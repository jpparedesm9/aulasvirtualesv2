package cloud.aulasvirtuales.lms.media.internal.domain;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "media_video")
public class MediaVideo {
    /** Error de un vídeo cuyo tamaño real en Bunny supera con mucho lo permitido (I-1). */
    public static final String OVER_QUOTA = "over-quota";
    /** Error de análisis: la ingesta del conocimiento de ese {@code arev} se dio por imposible (spec VIDEO_SERVICE §3.4/§3.9). */
    public static final String INGEST_FAILED = "INGEST_FAILED";

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private MediaProvider provider;
    @Column(name = "external_id", nullable = false) private String externalId;
    @Column(nullable = false) private String title;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private VideoStatus status;
    @Column(name = "encode_progress", nullable = false) private int encodeProgress;
    @Column(name = "duration_seconds") private Integer durationSeconds;
    @Column(name = "size_bytes") private Long sizeBytes;
    @Column(name = "thumbnail_url") private String thumbnailUrl;
    @Column(name = "declared_size_bytes") private Long declaredSizeBytes;
    @Column(name = "asset_id") private UUID assetId;
    private String error;
    @Column(name = "upload_expires_at") private Instant uploadExpiresAt;
    @Column(name = "analysis_status", nullable = false) private String analysisStatus = "none";
    @Column(name = "analysis_arev") private Integer analysisArev;
    @Column(name = "analysis_error") private String analysisError;
    @Column(name = "analysis_ingest_failures", nullable = false) private int analysisIngestFailures;
    @Column(name = "subtitle_languages", nullable = false) private String subtitleLanguages = "";
    @Column(nullable = false) private boolean storyboard;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected MediaVideo() { }

    public static MediaVideo youTube(UUID id, YouTubeLink link, String title, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.YOUTUBE;
        v.externalId = link.videoId();
        v.title = title;
        v.status = VideoStatus.READY;
        v.encodeProgress = 100;
        v.thumbnailUrl = link.thumbnailUrl();
        v.createdBy = createdBy;
        return v;
    }

    public static MediaVideo bunny(UUID id, String guid, String title, long declaredBytes, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.BUNNY;
        v.externalId = guid;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.createdBy = createdBy;
        return v;
    }

    /** Vídeo que el navegador sube directo a S3/R2: el objeto es el asset COURSE_VIDEO; external_id = id del asset. */
    public static MediaVideo s3(UUID id, UUID assetId, String title, long declaredBytes, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.S3;
        v.externalId = assetId.toString();
        v.assetId = assetId;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.createdBy = createdBy;
        return v;
    }

    /** Vídeo del servicio propio: external_id = id remoto (vid_…), sin asset; el navegador sube directo al bucket con una URL prefirmada. */
    public static MediaVideo videoService(UUID id, String externalId, String title, long declaredBytes, UUID createdBy, Instant uploadExpiresAt) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.VIDEO_SERVICE;
        v.externalId = externalId;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.uploadExpiresAt = uploadExpiresAt;
        v.createdBy = createdBy;
        return v;
    }

    /** S3: el objeto ya está subido y comprobado (HEAD). READY al instante, sin codificación. True si cambió. La duración (opcional) viene del navegador. */
    public boolean markUploaded(long realSize, Integer duration) {
        if (status == VideoStatus.READY) return false;
        updatedAt = Instant.now();
        status = VideoStatus.READY;
        encodeProgress = 100;
        sizeBytes = Math.max(0L, realSize);
        if (duration != null && duration > 0) durationSeconds = duration;
        error = null;
        return true;
    }

    /**
     * Aplica el estado leído en Bunny y devuelve true si algo cambió (así se deduplican webhooks y sondeos repetidos).
     * READY es terminal: un estado posterior distinto (re-codificación, aviso tardío) no lo degrada, no libera su cuota y no toca
     * la fila. En otro caso siempre renueva updated_at: el sondeo no lo vuelve a pedir antes de poll-min-age.
     */
    public boolean applyRemote(VideoStatus next, int progress, int length, long storageSize, String thumbnail) {
        if (status == VideoStatus.READY && next != VideoStatus.READY) return false;
        updatedAt = Instant.now();
        int p = Math.max(0, Math.min(100, progress));
        Integer duration = next == VideoStatus.READY ? Integer.valueOf(Math.max(0, length)) : durationSeconds;
        Long size = next == VideoStatus.READY ? Long.valueOf(Math.max(0L, storageSize)) : sizeBytes;
        String thumb = next == VideoStatus.READY ? thumbnail : thumbnailUrl;
        String err = next == VideoStatus.FAILED ? "bunny-status" : null;
        boolean changed = next != status || p != encodeProgress || !Objects.equals(duration, durationSeconds)
                || !Objects.equals(size, sizeBytes) || !Objects.equals(thumb, thumbnailUrl) || !Objects.equals(err, error);
        status = next;
        encodeProgress = p;
        durationSeconds = duration;
        sizeBytes = size;
        thumbnailUrl = thumb;
        error = err;
        return changed;
    }

    /**
     * Aplica la vista del servicio de vídeo (spec VIDEO_SERVICE §3.4) y devuelve true si algo cambió. {@code next} ya viene mapeado
     * (awaiting_upload/created → CREATED, processing → PROCESSING, ready → READY, failed/deleted → FAILED; para {@code deleted} el
     * llamador pasa {@code errorCode = "remote-deleted"}). READY es terminal: un estado posterior no lo degrada ni toca el vídeo, pero el
     * análisis sí sigue avanzando. CREATED no retrocede desde PROCESSING/UPLOADING. El análisis de un mismo {@code arev} que ya se dio
     * por fallido en la ingesta ({@link #INGEST_FAILED}) se conserva; un {@code arev} mayor lo sobrescribe y reinicia el contador; uno menor (lectura vieja) se ignora.
     */
    public boolean applyRemoteVideoService(VideoStatus next, Double durationSec, Long bytes, String errorCode,
                                           String analysisStatus, Integer analysisArev, String analysisError) {
        boolean wasReady = status == VideoStatus.READY;
        boolean changed = false;
        if (!wasReady && !(next == VideoStatus.CREATED && status != VideoStatus.CREATED)) {
            int p = switch (next) { case READY -> 100; case PROCESSING -> 50; default -> next == status ? encodeProgress : 0; };
            Integer duration = next == VideoStatus.READY && durationSec != null ? Integer.valueOf((int) Math.max(0L, Math.round(durationSec))) : durationSeconds;
            Long size = next == VideoStatus.READY && bytes != null ? Long.valueOf(Math.max(0L, bytes)) : sizeBytes;
            String thumb = next == VideoStatus.READY ? null : thumbnailUrl;
            String err = next == VideoStatus.FAILED ? (errorCode == null || errorCode.isBlank() ? "remote-failed" : errorCode) : null;
            changed = next != status || p != encodeProgress || !Objects.equals(duration, durationSeconds)
                    || !Objects.equals(size, sizeBytes) || !Objects.equals(thumb, thumbnailUrl) || !Objects.equals(err, error);
            status = next;
            encodeProgress = p;
            durationSeconds = duration;
            sizeBytes = size;
            thumbnailUrl = thumb;
            error = err;
        }
        String nextAnalysis = analysisStatus == null ? "none" : analysisStatus;
        // una lectura algo vieja (anterior a la petición de un análisis nuevo) no hace retroceder el arev
        boolean stale = analysisArev != null && this.analysisArev != null && analysisArev < this.analysisArev;
        boolean sameFailedIngest = INGEST_FAILED.equals(this.analysisError) && Objects.equals(analysisArev, this.analysisArev);
        if (!sameFailedIngest && !stale) {
            int failures = Objects.equals(analysisArev, this.analysisArev) ? analysisIngestFailures : 0;
            changed |= !nextAnalysis.equals(this.analysisStatus) || !Objects.equals(analysisArev, this.analysisArev)
                    || !Objects.equals(analysisError, this.analysisError) || failures != analysisIngestFailures;
            this.analysisStatus = nextAnalysis;
            this.analysisArev = analysisArev;
            this.analysisError = analysisError;
            this.analysisIngestFailures = failures;
        }
        if (!wasReady || changed) updatedAt = Instant.now();
        return changed;
    }

    /**
     * Idiomas de subtítulos (códigos separados por coma, ya saneados por el llamador) y storyboard tal como los informa el servicio.
     * Sobrescribe siempre: si los subtítulos desaparecen quedan en {@code ""}. Devuelve true si algo cambió.
     */
    public boolean applySubtitles(String languagesCsv, boolean hasStoryboard) {
        String next = languagesCsv == null ? "" : languagesCsv;
        boolean changed = !next.equals(subtitleLanguages) || hasStoryboard != storyboard;
        subtitleLanguages = next;
        storyboard = hasStoryboard;
        if (changed) updatedAt = Instant.now();
        return changed;
    }

    /**
     * El servicio aceptó un análisis (202): queda en {@code status} (normalmente {@code queued}) con su {@code arev} y sin error ni
     * fallos de ingesta. No toca el estado del vídeo. Si el servicio devolvió el mismo {@code arev} que ya estaba en cola o en curso,
     * no cambia nada.
     */
    public void analysisRequested(int arev, String status) {
        boolean active = "queued".equals(analysisStatus) || "running".equals(analysisStatus);
        if (active && Objects.equals(analysisArev, arev)) return;
        analysisStatus = status;
        analysisArev = arev;
        analysisError = null;
        analysisIngestFailures = 0;
        updatedAt = Instant.now();
    }

    /** Un intento de ingesta del conocimiento falló: devuelve el total de fallos seguidos de este {@code arev}. */
    public int recordIngestFailure() {
        updatedAt = Instant.now();
        return ++analysisIngestFailures;
    }

    /**
     * La ingesta de este {@code arev} se da por imposible (spec §3.9: 10 fallos seguidos): {@code analysis_status='failed'} con
     * {@link #INGEST_FAILED}. La relectura lo respeta mientras el servicio informe el mismo {@code arev} (ver {@link #applyRemoteVideoService}).
     */
    public void markIngestFailed() {
        updatedAt = Instant.now();
        analysisStatus = "failed";
        analysisError = INGEST_FAILED;
    }

    public void resetIngestFailures() {
        if (analysisIngestFailures == 0) return;
        updatedAt = Instant.now();
        analysisIngestFailures = 0;
    }

    /** Fallo detectado aquí (p. ej. Bunny ya no lo conoce). Un vídeo READY no se degrada. Devuelve true si algo cambió. */
    public boolean markFailed(String reason) {
        if (status == VideoStatus.READY) return false;
        updatedAt = Instant.now();
        boolean changed = status != VideoStatus.FAILED || !Objects.equals(error, reason);
        status = VideoStatus.FAILED;
        error = reason;
        return changed;
    }

    /**
     * Bunny informa un tamaño muy por encima de lo declarado (I-1): FAILED con {@code over-quota}, también desde READY (una
     * re-subida con la firma TUS aún vigente podría inflar un vídeo ya listo). FAILED no cuenta en la cuota. True si algo cambió.
     */
    public boolean markOverQuota() {
        if (status == VideoStatus.FAILED && OVER_QUOTA.equals(error)) return false;
        updatedAt = Instant.now();
        status = VideoStatus.FAILED;
        error = OVER_QUOTA;
        return true;
    }

    public UUID getId() { return id; }
    public MediaProvider getProvider() { return provider; }
    public String getExternalId() { return externalId; }
    public String getTitle() { return title; }
    public VideoStatus getStatus() { return status; }
    public int getEncodeProgress() { return encodeProgress; }
    public Integer getDurationSeconds() { return durationSeconds; }
    public Long getSizeBytes() { return sizeBytes; }
    public String getThumbnailUrl() { return thumbnailUrl; }
    public Long getDeclaredSizeBytes() { return declaredSizeBytes; }
    public UUID getAssetId() { return assetId; }
    public String getError() { return error; }
    public Instant getUploadExpiresAt() { return uploadExpiresAt; }
    public String getSubtitleLanguages() { return subtitleLanguages; }
    public boolean isStoryboard() { return storyboard; }
    public String getAnalysisStatus() { return analysisStatus; }
    public Integer getAnalysisArev() { return analysisArev; }
    public String getAnalysisError() { return analysisError; }
    public int getAnalysisIngestFailures() { return analysisIngestFailures; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
