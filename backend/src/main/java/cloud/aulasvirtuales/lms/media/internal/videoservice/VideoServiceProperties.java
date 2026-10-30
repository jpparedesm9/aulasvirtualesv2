package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Tiempos y topes (posterValidity: vigencia mínima del póster firmado; la real es de 1 h más, ver MediaService#posterUrls) del servicio de vídeo propio. Las credenciales y URLs NO están aquí: son ajustes de plataforma cifrados (VideoServiceConfigProvider). */
@ConfigurationProperties("app.media.videoservice")
public record VideoServiceProperties(@DefaultValue("https://api.aulasvirtuales.cloud") String webhookBaseUrl,
                                     @DefaultValue("5s") Duration connectTimeout,
                                     @DefaultValue("10s") Duration requestTimeout,
                                     @DefaultValue("PT2H") Duration playbackTtl,
                                     @DefaultValue Knowledge knowledge,
                                     @DefaultValue Index index,
                                     @DefaultValue("PT3H") Duration posterValidity) {

    /** El servicio rechaza tokens de reproducción con más de 24 h de vigencia: mejor fallar al arrancar que en cada reproducción. */
    private static final Duration MAX_PLAYBACK_TTL = Duration.ofHours(24);

    /** La URL del póster se redondea a la hora siguiente: caduca entre validity y validity + 1 h, y el servicio rechaza más de 24 h. */
    private static final Duration MIN_POSTER_VALIDITY = Duration.ofHours(1);
    private static final Duration MAX_POSTER_VALIDITY = Duration.ofHours(23);

    public VideoServiceProperties {
        if (webhookBaseUrl == null) webhookBaseUrl = "https://api.aulasvirtuales.cloud";
        if (connectTimeout == null) connectTimeout = Duration.ofSeconds(5);
        if (requestTimeout == null) requestTimeout = Duration.ofSeconds(10);
        if (requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalArgumentException("app.media.videoservice.request-timeout debe ser positivo (plazo total de cada petición hasta el último byte)");
        }
        if (playbackTtl == null) playbackTtl = Duration.ofHours(2);
        if (knowledge == null) knowledge = new Knowledge(0, 0, 0, null);
        if (index == null) index = new Index(true, 0, 0);
        if (posterValidity == null) posterValidity = Duration.ofHours(3);
        if (posterValidity.compareTo(MIN_POSTER_VALIDITY) < 0 || posterValidity.compareTo(MAX_POSTER_VALIDITY) > 0) {
            throw new IllegalArgumentException("app.media.videoservice.poster-validity debe estar entre PT1H y PT23H");
        }
        if (playbackTtl.isNegative() || playbackTtl.isZero() || playbackTtl.compareTo(MAX_PLAYBACK_TTL) > 0) {
            throw new IllegalArgumentException("app.media.videoservice.playback-ttl debe estar entre 1 ms y PT24H");
        }
    }

    /** URL que el superadministrador pega en el servicio de vídeo (webhooks del proyecto). */
    public String webhookUrl() {
        return webhookBaseUrl.replaceAll("/+$", "") + "/api/webhooks/video-service";
    }

    /** Topes de descarga de los artefactos de conocimiento (knowledge.json, chunks.jsonl, Markdown). */
    public record Knowledge(@DefaultValue("8388608") long maxKnowledgeBytes, @DefaultValue("33554432") long maxChunksBytes,
                            @DefaultValue("1048576") long maxMarkdownBytes, @DefaultValue("60s") Duration downloadTimeout) {
        public Knowledge {
            if (maxKnowledgeBytes <= 0) maxKnowledgeBytes = 8L * 1024 * 1024;
            if (maxChunksBytes <= 0) maxChunksBytes = 32L * 1024 * 1024;
            if (maxMarkdownBytes <= 0) maxMarkdownBytes = 1024 * 1024;
            if (downloadTimeout == null) downloadTimeout = Duration.ofSeconds(60);
            if (downloadTimeout.isNegative() || downloadTimeout.isZero()) {
                throw new IllegalArgumentException("app.media.videoservice.knowledge.download-timeout debe ser positivo (plazo total de cada descarga de artefacto)");
            }
        }
    }

    /** Indexación de los fragmentos en el almacén vectorial de AV. */
    public record Index(@DefaultValue("true") boolean enabled, @DefaultValue("64") int batchSize, @DefaultValue("256") int maxPerTick) {
        public Index {
            if (batchSize <= 0) batchSize = 64;
            if (maxPerTick <= 0) maxPerTick = 256;
        }
    }
}
