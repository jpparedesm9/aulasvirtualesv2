package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.VideoServiceClient;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.Integration;
import com.kiwikoders.video.model.StorageProfile;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * «Probar conexión» (spec §3.1): {@code auth} = {@code GET /v1/integration}, {@code profile} (solo si hay perfil) = que exista en
 * {@code GET /v1/storage-profiles}, {@code delivery} = {@code HEAD <entrega>/assets/player.js} con 200. Sin guardar nada; los mensajes
 * nunca llevan la clave ni las URLs.
 */
@Component
public class VideoServiceConnectionTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    private final VideoServiceClients clients;
    private final VideoServiceTransport transport;
    private final VideoServiceProperties props;

    public VideoServiceConnectionTester(VideoServiceClients clients, VideoServiceTransport transport, VideoServiceProperties props) {
        this.clients = clients;
        this.transport = transport;
        this.props = props;
    }

    public TestResult test(VideoServiceConfig proposed) {
        long t0 = System.nanoTime();
        if (proposed.apiKey().isEmpty()) return new TestResult(false, "config", "Falta la clave API del servicio de vídeo", 0);
        VideoServiceConfig c = VideoServiceConnector.withBaseUrl(proposed);
        Integration view;
        try {
            view = clients.call(c, client -> client.getIntegration());
        } catch (VideoServiceException e) {
            return new TestResult(false, "auth", describe(e), ms(t0));
        }
        if (!c.profile().isEmpty()) {
            try {
                List<String> names = clients.call(c, VideoServiceClient::listStorageProfiles).stream().map(StorageProfile::name).toList();
                if (!names.contains(c.profile())) {
                    return new TestResult(false, "profile", "El perfil de almacenamiento no existe en el proyecto", ms(t0));
                }
            } catch (VideoServiceException e) {
                return new TestResult(false, "profile", describe(e), ms(t0));
            }
        }
        try {
            int status = transport.headStatus(view.deliveryBaseUrl().replaceAll("/+$", "") + "/assets/player.js");
            if (status != 200) return new TestResult(false, "delivery", "La entrega respondió HTTP " + status + " al pedir el reproductor", ms(t0));
        } catch (VideoServiceException e) {
            return new TestResult(false, "delivery", describe(e), ms(t0));
        }
        StringBuilder message = new StringBuilder("Conexión correcta: API, perfil y entrega responden");
        if (!c.projectId().isEmpty() && !c.projectId().equals(view.projectId())) {
            message.append(". Aviso: la clave es de un proyecto distinto del conectado");
        }
        if (view.webhook().url() != null && !view.webhook().url().equals(props.webhookUrl())) {
            message.append(". Aviso: los webhooks del proyecto van a otra instalación");
        }
        return new TestResult(true, "delivery", message.toString(), ms(t0));
    }

    /**
     * Texto para la consola. Con status 0 un texto fijo por código; con respuesta, solo el código HTTP. Se evita {@code e.getMessage()} por
     * prudencia: aunque desde el SDK 0.3.0 los mensajes de error locales son constantes, el de una respuesta del servidor no es nuestro.
     */
    public static String describe(VideoServiceException e) {
        // ComputeHub blocks first: a 403 from the hub is not a rejected key
        switch (e.status() + " " + e.code()) {
            case "402 TENANT_SUSPENDED" -> { return "El proyecto está suspendido en ComputeHub: no acepta vídeos ni análisis nuevos (HTTP 402)"; }
            case "403 SERVICE_DISABLED" -> { return "El servicio de vídeo está desactivado en ComputeHub para este proyecto (HTTP 403)"; }
            case "403 KEY_SERVICE_MISMATCH" -> { return "La clave API no tiene permiso para el servicio de vídeo: crea en ComputeHub una clave para «video» (HTTP 403)"; }
            case "429 BUDGET_EXCEEDED" -> { return "Se alcanzó el tope de gasto del mes del servicio de vídeo (HTTP 429)"; }
            default -> { }
        }
        return switch (e.status()) {
            case 401, 403 -> "El servicio de vídeo rechazó la clave API (HTTP " + e.status() + ")";
            case 404 -> "El servicio de vídeo no encontró el recurso (HTTP 404)";
            case 0 -> switch (e.code()) {
                case "TIMEOUT" -> "Tiempo de espera agotado con el servicio de vídeo";
                case "INTERRUPTED" -> "Petición al servicio de vídeo interrumpida";
                case "CONFIG_INVALID" -> "La URL o la clave API del servicio de vídeo no son válidas";
                case "INVALID_RESPONSE" -> "El servicio de vídeo devolvió una respuesta no válida";
                case "RESPONSE_TOO_LARGE" -> "El servicio de vídeo devolvió una respuesta demasiado grande";
                case "ARTIFACT_URL_INVALID" -> "La URL de entrega del servicio de vídeo no es válida";
                default -> "Sin conexión con el servicio de vídeo";
            };
            default -> "El servicio de vídeo respondió HTTP " + e.status();
        };
    }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
