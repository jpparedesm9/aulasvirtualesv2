package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.time.Instant;

/**
 * Vista mínima de {@code GET /v1/videos/:id} (spec §2.5). {@code analysisStatus} vale "none" cuando el servicio no informa análisis.
 * Los campos ausentes o nulos del servicio llegan como {@code null}.
 */
public record VideoServiceVideoView(String id, String status, String externalId, Double durationSec, Long bytes, String errorCode,
                                    String analysisStatus, Integer analysisArev, String analysisError, Instant uploadExpiresAt) { }
