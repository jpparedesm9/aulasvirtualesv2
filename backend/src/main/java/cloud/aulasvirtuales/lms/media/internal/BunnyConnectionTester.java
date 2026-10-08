package cloud.aulasvirtuales.lms.media.internal;

import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** «Probar conexión»: una consulta de colecciones con la clave real valida biblioteca y API key (spec §6). Sin guardar nada. */
@Component
public class BunnyConnectionTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    private final BunnyHttpClient client;

    public BunnyConnectionTester(BunnyHttpClient client) {
        this.client = client;
    }

    public TestResult test(BunnyConfig c) {
        long t0 = System.nanoTime();
        if (!c.isConfigured()) return new TestResult(false, "config", "Falta el id de biblioteca o la clave API", 0);
        try {
            long n = client.countCollections(c);
            return new TestResult(true, "done", "Conexión correcta (" + n + " colecciones)", ms(t0));
        } catch (BunnyException e) {
            return new TestResult(false, "collections", describe(e), ms(t0));
        }
    }

    static String describe(BunnyException e) {
        return switch (e.status()) {
            case 401, 403 -> "Bunny rechazó la clave API para esta biblioteca (HTTP " + e.status() + ")";
            case 404 -> "La biblioteca no existe (HTTP 404)";
            case 0 -> e.getMessage();
            default -> "Bunny respondió HTTP " + e.status();
        };
    }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
