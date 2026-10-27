package cloud.aulasvirtuales.lms.media.internal.videoservice;

/**
 * Datos de {@code POST /v1/videos} con subida directa (spec §2.2). {@code profile} y {@code durationSec} son opcionales (null/vacío = se omiten);
 * {@code analysisLanguage} vacío = sin idioma explícito. {@code contentType} debe ir ya en minúsculas.
 */
public record CreateUploadRequest(String externalId, String collection, String title, String filename, long sizeBytes, String contentType,
                                  String profile, Double durationSec, String tenantId, String itemId, boolean analysisEnabled,
                                  String analysisLanguage) { }
