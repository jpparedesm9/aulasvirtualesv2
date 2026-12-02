package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.kiwikoders.video.VideoServiceException;
import java.util.Optional;

/**
 * Class: HubBlocks
 *
 * Recognises the refusals the video service gateway gives once its project is governed by ComputeHub: the project suspended
 * ({@code 402 TENANT_SUSPENDED}, new work only), the video service turned off ({@code 403 SERVICE_DISABLED}, the whole API) and the
 * monthly cap reached ({@code 429 BUDGET_EXCEEDED}, new work only). Only the exact status and code pair counts.
 * Plan: docs/superpowers/plans/2026-12-01-video-service-errores-del-hub.md.
 */
public final class HubBlocks {
    private HubBlocks() { }

    /**
     * Function: errorFor
     *
     * Parameters:
     *   e - a failure from the video service SDK.
     *
     * Returns:
     *   The error code to show the user for a ComputeHub block, or empty for any other failure.
     */
    public static Optional<ErrorCode> errorFor(VideoServiceException e) {
        if (is(e, 402, "TENANT_SUSPENDED")) return Optional.of(ErrorCode.VIDEO_SERVICE_SUSPENDED);
        if (is(e, 403, "SERVICE_DISABLED")) return Optional.of(ErrorCode.VIDEO_SERVICE_DISABLED);
        if (is(e, 429, "BUDGET_EXCEEDED")) return Optional.of(ErrorCode.VIDEO_SERVICE_BUDGET_EXCEEDED);
        return Optional.empty();
    }

    /**
     * Function: waitsForTheHub
     *
     * Parameters:
     *   e - a failure from the video service SDK.
     *
     * Returns:
     *   True when the project is suspended or its video service is turned off: states lifted from ComputeHub, so background work
     *   should wait instead of counting a failure. The cap ({@code 429}) is already transient for the SDK.
     */
    public static boolean waitsForTheHub(VideoServiceException e) {
        return is(e, 402, "TENANT_SUSPENDED") || is(e, 403, "SERVICE_DISABLED");
    }

    private static boolean is(VideoServiceException e, int status, String code) {
        return e.status() == status && code.equals(e.code());
    }
}
