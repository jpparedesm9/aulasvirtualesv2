package cloud.aulasvirtuales.lms.material;

import cloud.aulasvirtuales.lms.media.MediaProvider;

/**
 * Class: QuotaView
 *
 * The institution's usage and effective limits (bytes): files (R2) and video (a single quota for S3 and the video service).
 * {@code videoProvider} is the destination of new videos; with S3, {@code maxVideoBytes} is already capped by the technical limit of a
 * PUT (1 GiB by default).
 */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes,
                        long videoBytesUsed, long videoBytesLimit, long maxVideoBytes, MediaProvider videoProvider) { }
