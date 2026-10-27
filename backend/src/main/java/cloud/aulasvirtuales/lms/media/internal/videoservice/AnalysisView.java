package cloud.aulasvirtuales.lms.media.internal.videoservice;

/**
 * Vista de {@code GET /v1/videos/:id/analysis} (spec §2.8). Las URLs de artefactos son GET prefirmadas de 3600 s: se descargan sin
 * {@code Authorization}, no se almacenan ni se registran, y {@code toString} no las muestra.
 */
public record AnalysisView(String id, String status, String stage, Integer arev, String errorCode, String knowledgeUrl, String chunksUrl,
                           String markdownUrl) {

    @Override
    public String toString() {
        return "AnalysisView[id=" + id + ", status=" + status + ", stage=" + stage + ", arev=" + arev + ", errorCode=" + errorCode + "]";
    }
}
