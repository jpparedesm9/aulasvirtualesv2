package cloud.aulasvirtuales.lms.media;

/**
 * Enum: MediaProvider
 *
 * Video provider: S3/R2 (direct upload), YouTube or VIDEO_SERVICE (the in-house video service, the default destination when it is
 * configured).
 */
public enum MediaProvider { YOUTUBE, S3, VIDEO_SERVICE }
