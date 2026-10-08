package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.VideoStatus;
import java.util.Optional;

/** Estado de la API de Bunny → estado propio (spec §5). Un código desconocido no cambia nada. */
final class BunnyStatus {
    private BunnyStatus() { }

    static Optional<VideoStatus> fromApi(int code) {
        return switch (code) {
            case 0 -> Optional.of(VideoStatus.CREATED);
            case 1, 2, 3, 7, 8 -> Optional.of(VideoStatus.PROCESSING);   // Uploaded, Processing, Transcoding, JIT
            case 4 -> Optional.of(VideoStatus.READY);                     // Finished
            case 5, 6 -> Optional.of(VideoStatus.FAILED);                 // Error, UploadFailed
            default -> Optional.empty();
        };
    }
}
