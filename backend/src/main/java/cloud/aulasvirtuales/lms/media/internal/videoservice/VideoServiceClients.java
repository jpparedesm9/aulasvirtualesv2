package cloud.aulasvirtuales.lms.media.internal.videoservice;

import jakarta.annotation.PreDestroy;
import java.net.http.HttpClient;
import org.springframework.stereotype.Component;

/**
 * Cliente HTTP compartido del servicio de vídeo: sin redirecciones (una redirección a otro origen nunca se sigue ni arrastra cabeceras) y
 * con el plazo de conexión de {@code app.media.videoservice.connect-timeout}. Lo cierra el contenedor al parar.
 */
@Component
public class VideoServiceClients {

    private final HttpClient http;

    public VideoServiceClients(VideoServiceProperties props) {
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    HttpClient http() { return http; }

    @PreDestroy
    void close() { http.close(); }
}
