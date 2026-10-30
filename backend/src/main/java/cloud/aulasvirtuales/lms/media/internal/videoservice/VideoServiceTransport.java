package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.VideoServiceException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * {@code HEAD} sin credenciales a la entrega del servicio de vídeo (p. ej. el reproductor), fuera de la API. Sin redirecciones y con plazo
 * total. Las descargas de artefactos del análisis ya no pasan por aquí: las hace el SDK con su {@code ArtifactPolicy}.
 * Lanza la {@link VideoServiceException} del SDK con status 0 y un código propio ({@code ARTIFACT_URL_INVALID}, {@code NETWORK_ERROR},
 * {@code TIMEOUT}, {@code INTERRUPTED}); los mensajes son fijos y nunca llevan la URL ni la causa. HTTP bloqueante: invocar fuera de toda
 * transacción.
 */
@Component
public class VideoServiceTransport {

    private final VideoServiceProperties props;
    private final HttpClient http;

    public VideoServiceTransport(VideoServiceProperties props, VideoServiceClients clients) {
        this.props = props;
        this.http = clients.http();
    }

    /**
     * {@code HEAD} sin credenciales a una URL de la entrega (p. ej. el reproductor): solo devuelve el código HTTP. Sin redirecciones y con
     * plazo total; el mensaje de error nunca lleva la URL.
     */
    public int headStatus(String url) {
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(url)).timeout(props.requestTimeout()).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new VideoServiceException(0, "ARTIFACT_URL_INVALID", "la URL de entrega del servicio de vídeo contiene caracteres no válidos");
        }
        CompletableFuture<HttpResponse<Void>> pending = null;
        try {
            pending = http.sendAsync(req, HttpResponse.BodyHandlers.discarding());
            return pending.get(props.requestTimeout().toNanos(), TimeUnit.NANOSECONDS).statusCode();
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "TIMEOUT", "tiempo de espera agotado con el servicio de vídeo");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException) throw new VideoServiceException(0, "TIMEOUT", "tiempo de espera agotado con el servicio de vídeo");
            throw new VideoServiceException(0, "NETWORK_ERROR", "sin conexión con la entrega del servicio de vídeo");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "INTERRUPTED", "petición al servicio de vídeo interrumpida");
        } finally {
            if (pending != null) pending.cancel(true);
        }
    }
}
