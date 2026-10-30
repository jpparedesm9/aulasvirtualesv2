package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.ArtifactPolicy;
import com.kiwikoders.video.VideoServiceClient;
import com.kiwikoders.video.VideoServiceException;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * Cliente HTTP compartido del servicio de vídeo: sin redirecciones (una redirección a otro origen nunca se sigue ni arrastra cabeceras) y
 * con el plazo de conexión de {@code app.media.videoservice.connect-timeout}. Lo cierra el contenedor al parar. {@link #forConfig} construye
 * sobre él un cliente del SDK por llamada: la configuración cambia en caliente desde la consola.
 */
@Component
public class VideoServiceClients {

    static final String USER_AGENT = "aulasvirtuales-backend";

    private static final java.util.regex.Pattern SAFE_CODE = java.util.regex.Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");

    /** Tope del cuerpo de cada respuesta JSON de la API (los artefactos los descarga el SDK con el tope de cada llamada). */
    static final long MAX_RESPONSE_BYTES = 256 * 1024;

    private final VideoServiceProperties props;
    private final HttpClient http;

    public VideoServiceClients(VideoServiceProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    HttpClient http() { return http; }

    /**
     * Cliente del SDK para {@code c}: un objeto fino, sin estado propio.
     * Sin reintentos (AV ya reintenta en sus colas y sondeos).
     * Plazo TOTAL {@code request-timeout}, hasta el último byte de la respuesta y no solo hasta las cabeceras.
     * Tope de {@value #MAX_RESPONSE_BYTES} bytes de cuerpo: superarlo da {@code 0 RESPONSE_TOO_LARGE}, definitivo y sin el cuerpo en el mensaje.
     * Las descargas de artefactos usan {@link ArtifactPolicy} con plazo total {@code knowledge.download-timeout}.
     * Se confía también en el origen de la entrega configurada; si no es un origen http(s) válido se ignora.
     * Quien llama ya comprobó que la configuración está completa.
     * Una URL base o una clave con caracteres no válidos da {@link VideoServiceException} {@code 0 CONFIG_INVALID} con mensaje fijo (nunca la clave ni la URL).
     */
    public VideoServiceClient forConfig(VideoServiceConfig c) {
        try {
            String base = c.apiBaseUrl().replaceAll("/+$", "");
            HttpRequest.newBuilder(URI.create(base + "/v1/videos")).header("Authorization", "Bearer " + c.apiKey());   // misma validación que el SDK
            ArtifactPolicy.Builder policy = ArtifactPolicy.builder().timeout(props.knowledge().downloadTimeout());
            String delivery = c.deliveryOrigin();
            if (!delivery.isEmpty()) {
                try {
                    policy.trustOrigin(delivery);   // el origen de la API ya lo acepta el SDK; la entrega puede ser http o privada (staging)
                } catch (IllegalArgumentException ignored) {
                    // no es un origen http(s): no se confía en él, pero no por eso falla toda llamada a la API
                }
            }
            return VideoServiceClient.builder().httpClient(http).apiKey(c.apiKey()).baseUrl(base).timeout(props.requestTimeout())
                    .maxResponseBytes(MAX_RESPONSE_BYTES).maxRetries(0).userAgent(USER_AGENT).artifactPolicy(policy.build()).build();
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) {
            throw new VideoServiceException(0, "CONFIG_INVALID", "la URL o la clave API del servicio de vídeo no son válidas");
        }
    }

    /**
     * {@code op} sobre el cliente del SDK de {@code c} con una sola excepción para quien llama: una respuesta 2xx que el SDK no sabe leer
     * (JSON roto, tipos inesperados → {@code IllegalArgumentException} u otra no comprobada, o sin cuerpo) se convierte en
     * {@link VideoServiceException} {@code 0 INVALID_RESPONSE} con mensaje fijo, como hacía el cliente propio. Definitivo para
     * {@code isTransient}; nunca tumba un lote ni da un 500.
     */
    public <T> T call(VideoServiceConfig c, Function<VideoServiceClient, T> op) {
        VideoServiceClient client = forConfig(c);
        T result;
        try {
            result = op.apply(client);
        } catch (VideoServiceException e) {
            throw sanitised(e);
        } catch (RuntimeException e) {
            throw invalidResponse();
        }
        if (result == null) throw invalidResponse();
        return result;
    }

    /**
     * El {@code error.code} del cuerpo llega tal cual al SDK y de ahí a {@code last_error}, auditoría, mensajes y logs: solo pasa si encaja
     * en {@code ^[A-Za-z0-9_.-]{1,64}$}. Si no (o vacío) → misma etiqueta de estado {@code HTTP_<status>}, con mensaje fijo, sin causa ni
     * detalles. Con estado 0 solo se conservan los códigos propios del SDK (TIMEOUT, RESPONSE_TOO_LARGE…, mensajes constantes); cualquier otro →
     * {@code INVALID_RESPONSE}.
     */
    private static VideoServiceException sanitised(VideoServiceException e) {
        String code = e.code();
        if (code != null && SAFE_CODE.matcher(code).matches()) return e;
        if (e.status() != 0) return new VideoServiceException(e.status(), "HTTP_" + e.status(), "error del servicio de vídeo");
        return new VideoServiceException(0, "INVALID_RESPONSE", "respuesta del servicio de vídeo no válida");
    }

    private static VideoServiceException invalidResponse() {
        return new VideoServiceException(0, "INVALID_RESPONSE", "respuesta del servicio de vídeo no válida");
    }

    /**
     * Texto apto para logs de un fallo que puede venir del SDK: su mensaje puede llevar el host (red) o el {@code error.message} del cuerpo,
     * así que de una {@link VideoServiceException} solo salen estado y código; de cualquier otra, solo el nombre de la clase.
     */
    public static String safeDescription(Throwable e) {
        if (e instanceof VideoServiceException v) return "VideoServiceException " + v.status() + " " + v.code();
        return e == null ? "?" : e.getClass().getSimpleName();
    }

    @PreDestroy
    public void close() { http.close(); }
}
