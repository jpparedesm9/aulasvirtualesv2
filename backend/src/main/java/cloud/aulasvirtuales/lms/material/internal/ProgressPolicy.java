package cloud.aulasvirtuales.lms.material.internal;

import java.time.Duration;
import java.time.Instant;

/**
 * Class: ProgressPolicy
 *
 * Pure progress rules (spec 2026-10-13-progreso-del-estudiante, «Reglas del servidor»): how much a heartbeat may add, from which
 * percentage a video counts as watched ({@code THRESHOLD}, 90 %) and how the percentage is computed.
 */
final class ProgressPolicy {

    static final int MAX_BEAT_SECONDS = 30;
    static final int SLACK_SECONDS = 2;
    static final int MAX_PLAYBACK_RATE = 2;
    static final double THRESHOLD = 0.9;
    static final int MAX_DURATION_SECONDS = 86_400;

    private ProgressPolicy() { }

    /**
     * Function: effectiveDelta
     *
     * Seconds a heartbeat may add: never negative, never more than 30 nor more than 2x the real elapsed time + 2 s (the player
     * supports up to 2x speed, so at 2x, 2 s of media are measured for every real second). With no previous heartbeat only the 30 s
     * cap applies.
     */
    static int effectiveDelta(int requested, Instant lastBeat, Instant now) {
        int cap = MAX_BEAT_SECONDS;
        if (lastBeat != null) {
            long elapsed = Math.max(0, Duration.between(lastBeat, now).getSeconds());
            cap = (int) Math.min(MAX_BEAT_SECONDS, MAX_PLAYBACK_RATE * elapsed + SLACK_SECONDS);
        }
        return Math.max(0, Math.min(requested, cap));
    }

    static int clampPosition(int position, Integer duration) {
        int p = Math.max(0, position);
        return duration == null ? p : Math.min(p, duration);
    }

    /**
     * Function: reachesThreshold
     *
     * Tells whether the watched seconds reach 90 % of the duration (rounded up); false if the duration is not positive.
     */
    static boolean reachesThreshold(int watchedSeconds, int durationSeconds) {
        return durationSeconds > 0 && watchedSeconds >= (int) Math.ceil(durationSeconds * THRESHOLD);
    }

    /**
     * Function: percent
     *
     * Rounded integer percentage; 0 if the total is not positive.
     */
    static int percent(int done, int total) {
        return total <= 0 ? 0 : (int) Math.round(100.0 * done / total);
    }
}
