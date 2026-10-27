package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.net.URI;

/**
 * Ajustes vigentes del servicio de vídeo (descifrados). toString() nunca incluye las claves: este objeto puede acabar en un log.
 * {@code analysis} vacío equivale a «on» (decisión §11 del diseño).
 */
public record VideoServiceConfig(String apiBaseUrl, String deliveryBaseUrl, String projectId, String apiKey, String playbackSecret,
                                 String webhookSecret, String profile, String analysis, String analysisLanguage) {

    public VideoServiceConfig {
        apiBaseUrl = blankToEmpty(apiBaseUrl);
        deliveryBaseUrl = blankToEmpty(deliveryBaseUrl);
        projectId = blankToEmpty(projectId);
        apiKey = blankToEmpty(apiKey);
        playbackSecret = blankToEmpty(playbackSecret);
        webhookSecret = blankToEmpty(webhookSecret);
        profile = blankToEmpty(profile);
        analysis = blankToEmpty(analysis);
        analysisLanguage = blankToEmpty(analysisLanguage);
    }

    /** Gateway, entrega, proyecto, clave API y secreto de reproducción: basta para subir, consultar y reproducir. */
    public boolean isConfigured() {
        return !apiBaseUrl.isEmpty() && !deliveryBaseUrl.isEmpty() && !projectId.isEmpty() && !apiKey.isEmpty() && !playbackSecret.isEmpty();
    }

    public boolean canVerifyWebhooks() { return !webhookSecret.isEmpty(); }

    /** Ausente = on. */
    public boolean analysisRequested() { return !"off".equals(analysis); }

    /** Origen (esquema, host y puerto) de la entrega para la CSP y el postMessage, o "" si no hay URL. */
    public String deliveryOrigin() {
        if (deliveryBaseUrl.isEmpty()) return "";
        try {
            URI u = URI.create(deliveryBaseUrl);
            if (u.getScheme() == null || u.getHost() == null) return "";
            return u.getScheme() + "://" + u.getHost() + (u.getPort() >= 0 ? ":" + u.getPort() : "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Lo propuesto (no vacío) sobre lo vigente: para «Probar conexión» antes de guardar. */
    public VideoServiceConfig withProposed(VideoServiceConfig p) {
        return new VideoServiceConfig(or(p.apiBaseUrl, apiBaseUrl), or(p.deliveryBaseUrl, deliveryBaseUrl), or(p.projectId, projectId),
                or(p.apiKey, apiKey), or(p.playbackSecret, playbackSecret), or(p.webhookSecret, webhookSecret), or(p.profile, profile),
                or(p.analysis, analysis), or(p.analysisLanguage, analysisLanguage));
    }

    @Override
    public String toString() {
        return "VideoServiceConfig[apiBaseUrl=" + apiBaseUrl + ", deliveryBaseUrl=" + deliveryBaseUrl + ", projectId=" + projectId
                + ", apiKey=" + mask(apiKey) + ", playbackSecret=" + mask(playbackSecret) + ", webhookSecret=" + mask(webhookSecret) + "]";
    }

    private static String mask(String secret) { return secret.isEmpty() ? "-" : "****"; }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }

    private static String or(String proposed, String current) { return proposed.isBlank() ? current : proposed; }
}
