package cloud.aulasvirtuales.lms.platform.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Freno del login de plataforma.
 *
 * @param threshold intentos admitidos por cuenta y ventana desde direcciones no reconocidas, y fallos seguidos que
 *                  tolera una dirección reconocida antes de dejar de serlo; 0 lo desactiva
 * @param window    duración de la ventana compartida
 * @param remember  tiempo que una dirección sigue reconocida desde su último login correcto
 */
@ConfigurationProperties("app.platform.login-throttle")
public record PlatformLoginThrottleProperties(@DefaultValue("5") int threshold,
                                              @DefaultValue("PT30M") Duration window,
                                              @DefaultValue("P90D") Duration remember) {

    private static final int MAX_THRESHOLD = 100;
    private static final Duration MIN_WINDOW = Duration.ofMinutes(1);
    private static final Duration MAX_WINDOW = Duration.ofHours(24);
    private static final Duration MIN_REMEMBER = Duration.ofHours(1);
    private static final Duration MAX_REMEMBER = Duration.ofDays(366);

    public PlatformLoginThrottleProperties {
        if (threshold < 0 || threshold > MAX_THRESHOLD) {
            throw new IllegalArgumentException("app.platform.login-throttle.threshold debe estar entre 0 y " + MAX_THRESHOLD);
        }
        requireBetween("window", window, MIN_WINDOW, MAX_WINDOW);
        requireBetween("remember", remember, MIN_REMEMBER, MAX_REMEMBER);
    }

    public boolean enabled() { return threshold > 0; }

    private static void requireBetween(String name, Duration value, Duration min, Duration max) {
        if (value == null || value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException("app.platform.login-throttle." + name + " debe estar entre " + min + " y " + max);
        }
    }
}
