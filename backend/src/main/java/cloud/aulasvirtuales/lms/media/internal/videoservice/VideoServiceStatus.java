package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.media.VideoStatus;
import java.util.Optional;

/** Estado de la API del servicio de vídeo → estado propio (spec §3.4). Un valor desconocido no cambia nada. */
public final class VideoServiceStatus {
    private VideoServiceStatus() { }

    public static Optional<VideoStatus> fromApi(String status) {
        if (status == null) return Optional.empty();
        return switch (status) {
            case "awaiting_upload", "created" -> Optional.of(VideoStatus.CREATED);
            case "processing" -> Optional.of(VideoStatus.PROCESSING);
            case "ready" -> Optional.of(VideoStatus.READY);
            case "failed", "deleted" -> Optional.of(VideoStatus.FAILED);
            default -> Optional.empty();
        };
    }
}
