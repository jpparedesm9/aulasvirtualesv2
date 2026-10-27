package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.VideoServiceClient;
import com.kiwikoders.video.VideoServiceException;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import org.springframework.stereotype.Component;

/**
 * Cliente HTTP compartido del servicio de vídeo: sin redirecciones (una redirección a otro origen nunca se sigue ni arrastra cabeceras) y
 * con el plazo de conexión de {@code app.media.videoservice.connect-timeout}. Lo cierra el contenedor al parar. {@link #forConfig} construye
 * sobre él un cliente del SDK por llamada: la configuración cambia en caliente desde la consola.
 */
@Component
public class VideoServiceClients {

    static final String USER_AGENT = "aulasvirtuales-backend";

    private final VideoServiceProperties props;
    private final HttpClient http;

    public VideoServiceClients(VideoServiceProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    HttpClient http() { return http; }

    /**
     * Cliente del SDK para {@code c} (objeto fino, sin estado propio): sin reintentos (AV ya reintenta en sus colas y sondeos), plazo
     * {@code request-timeout}. Quien llama ya comprobó que la configuración está completa. Una URL base o una clave con caracteres no válidos
     * → {@link VideoServiceException} {@code 0 CONFIG_INVALID} con mensaje fijo (nunca la clave ni la URL), en vez de un error del JDK.
     */
    public VideoServiceClient forConfig(VideoServiceConfig c) {
        try {
            String base = c.apiBaseUrl().replaceAll("/+$", "");
            HttpRequest.newBuilder(URI.create(base + "/v1/videos")).header("Authorization", "Bearer " + c.apiKey());   // misma validación que el SDK
            return VideoServiceClient.builder().httpClient(http).apiKey(c.apiKey()).baseUrl(base).timeout(props.requestTimeout())
                    .maxRetries(0).userAgent(USER_AGENT).build();
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) {
            throw new VideoServiceException(0, "CONFIG_INVALID", "la URL o la clave API del servicio de vídeo no son válidas");
        }
    }

    @PreDestroy
    public void close() { http.close(); }
}
