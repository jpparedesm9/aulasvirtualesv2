package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/**
 * Class: VideoStatusChanged
 *
 * A video's state changed (upload completed, or reread from the video service by webhook or polling). It is published inside the
 * transaction that saves it; whoever reacts by locking other rows must do it after the commit (lock order course → video).
 */
public record VideoStatusChanged(UUID videoId, VideoStatus status) { }
