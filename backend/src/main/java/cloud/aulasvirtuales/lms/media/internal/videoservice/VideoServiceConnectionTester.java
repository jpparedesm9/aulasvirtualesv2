package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * «Probar conexión» (spec §3.1): {@code auth} = {@code GET /v1/allowed-origins}, {@code profile} (solo si hay perfil) = que exista en
 * {@code GET /v1/storage-profiles}, {@code delivery} = {@code HEAD <entrega>/assets/player.js} con 200. Sin guardar nada; los mensajes
 * nunca llevan la clave ni las URLs.
 */
@Component
public class VideoServiceConnectionTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    private final VideoServiceHttpClient client;
    private final VideoServiceTransport transport;

    public VideoServiceConnectionTester(VideoServiceHttpClient client, VideoServiceTransport transport) {
        this.client = client;
        this.transport = transport;
    }

    public TestResult test(VideoServiceConfig c) {
        long t0 = System.nanoTime();
        if (!c.isConfigured()) return new TestResult(false, "config", "Faltan la URL del gateway o de la entrega, el proyecto, la clave API o el secreto de reproducción", 0);
        try {
            client.getAllowedOrigins(c);
        } catch (VideoServiceException e) {
            return new TestResult(false, "auth", describe(e), ms(t0));
        }
        if (!c.profile().isEmpty()) {
            try {
                if (!client.listStorageProfiles(c).contains(c.profile())) {
                    return new TestResult(false, "profile", "El perfil de almacenamiento no existe en el proyecto", ms(t0));
                }
            } catch (VideoServiceException e) {
                return new TestResult(false, "profile", describe(e), ms(t0));
            }
        }
        try {
            int status = transport.headStatus(c.deliveryBaseUrl().replaceAll("/+$", "") + "/assets/player.js");
            if (status != 200) return new TestResult(false, "delivery", "La entrega respondió HTTP " + status + " al pedir el reproductor", ms(t0));
        } catch (VideoServiceException e) {
            return new TestResult(false, "delivery", describe(e), ms(t0));
        } catch (com.kiwikoders.video.VideoServiceException e) {
            return new TestResult(false, "delivery", describeTransport(e), ms(t0));
        }
        return new TestResult(true, "delivery", "Conexión correcta: API, perfil y entrega responden", ms(t0));
    }

    static String describe(VideoServiceException e) {
        return switch (e.status()) {
            case 401, 403 -> "El servicio de vídeo rechazó la clave API (HTTP " + e.status() + ")";
            case 404 -> "El servicio de vídeo no encontró el recurso (HTTP 404)";
            case 0 -> e.getMessage();
            default -> "El servicio de vídeo respondió HTTP " + e.status();
        };
    }

    /** Fallo del transporte (SDK): status 0 con mensaje fijo, o el HTTP no 2xx; nunca la URL. */
    static String describeTransport(com.kiwikoders.video.VideoServiceException e) {
        return e.status() == 0 ? e.getMessage() : "El servicio de vídeo respondió HTTP " + e.status();
    }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
