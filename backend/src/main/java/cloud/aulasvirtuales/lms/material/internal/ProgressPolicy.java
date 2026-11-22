package cloud.aulasvirtuales.lms.material.internal;

import java.time.Duration;
import java.time.Instant;

/**
 * Class: ProgressPolicy
 *
 * Reglas puras del progreso (spec 2026-10-13-progreso-del-estudiante, «Reglas del servidor»): cuánto puede sumar un latido, a partir de
 * qué porcentaje se da un vídeo por visto ({@code THRESHOLD}, 90 %) y cómo se calcula el porcentaje.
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
     * Segundos que un latido puede sumar: nunca negativos, nunca más de 30 ni más que 2x el tiempo real transcurrido + 2 s (el
     * reproductor admite hasta 2x de velocidad, así que a 2x se miden 2 s de medio por cada segundo real). Sin latido previo solo rige el
     * tope de 30 s.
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
     * Indica si los segundos vistos alcanzan el 90 % de la duración (redondeado hacia arriba); falso si la duración no es positiva.
     */
    static boolean reachesThreshold(int watchedSeconds, int durationSeconds) {
        return durationSeconds > 0 && watchedSeconds >= (int) Math.ceil(durationSeconds * THRESHOLD);
    }

    /**
     * Function: percent
     *
     * Porcentaje entero redondeado; 0 si el total no es positivo.
     */
    static int percent(int done, int total) {
        return total <= 0 ? 0 : (int) Math.round(100.0 * done / total);
    }
}
