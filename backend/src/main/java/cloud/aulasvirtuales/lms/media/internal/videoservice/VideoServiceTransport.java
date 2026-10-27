package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.VideoServiceException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * Peticiones SIN credenciales que no son de la API del servicio de vídeo: {@code HEAD} a la entrega y descarga de artefactos del análisis
 * (URLs prefirmadas). Sin redirecciones, con plazo total y, en las descargas, con {@link ArtifactUrlPolicy} y tope de bytes. Lanza la
 * {@link VideoServiceException} del SDK con status 0 y un código propio ({@code ARTIFACT_URL_INVALID}, {@code ARTIFACT_URL_REJECTED},
 * {@code ARTIFACT_TOO_LARGE}, {@code NETWORK_ERROR}, {@code TIMEOUT}, {@code INTERRUPTED}) o, ante un HTTP no 2xx, el status con
 * {@code HTTP_<status>}. Los mensajes son fijos: nunca llevan la URL, el cuerpo ni el mensaje de la causa. HTTP bloqueante: invocar fuera
 * de toda transacción.
 */
@Component
public class VideoServiceTransport {

    private final VideoServiceProperties props;
    private final HttpClient http;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();
    /** Resolución DNS de los hosts de artefactos (costura para pruebas). */
    private volatile ArtifactUrlPolicy.Resolver resolver = java.net.InetAddress::getAllByName;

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

    /**
     * {@code GET} sin credenciales de un artefacto del análisis (URL prefirmada de {@code Analysis.artifacts()} del SDK). Antes de cualquier petición la URL
     * pasa {@link ArtifactUrlPolicy} (https a un host público, o el origen de la API/entrega configuradas); sin redirecciones, plazo total
     * {@code knowledge.downloadTimeout} (resolución + cabeceras + cuerpo) y tope de {@code maxBytes} sobre los bytes LEÍDOS (no se fía de
     * {@code Content-Length}). Ningún mensaje lleva la URL ni el cuerpo.
     */
    public byte[] downloadArtifact(VideoServiceConfig c, String url, long maxBytes) {
        Duration timeout = props.knowledge().downloadTimeout();
        long deadline = System.nanoTime() + timeout.toNanos();
        HttpRequest req;
        try {
            ArtifactUrlPolicy.Resolver r = resolver;
            URI uri = reader.submit(() -> ArtifactUrlPolicy.check(c, url, r)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            req = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "TIMEOUT", "tiempo de espera agotado descargando un artefacto del análisis");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof VideoServiceException v) throw v;
            throw new VideoServiceException(0, "ARTIFACT_URL_INVALID", "la URL de un artefacto del análisis no es válida");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "INTERRUPTED", "descarga de un artefacto del análisis interrumpida");
        } catch (IllegalArgumentException e) {
            throw new VideoServiceException(0, "ARTIFACT_URL_INVALID", "la URL de un artefacto del análisis no es válida");
        }
        int cap = (int) Math.min(Math.max(0, maxBytes), Integer.MAX_VALUE - 8);
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            pending = http.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            int status = r.statusCode();
            if (status < 200 || status >= 300) throw new VideoServiceException(status, "HTTP_" + status, "el almacén de artefactos respondió HTTP " + status);
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(cap + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (bytes.length > cap) throw new VideoServiceException(0, "ARTIFACT_TOO_LARGE", "artefacto del análisis demasiado grande");
            return bytes;
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "TIMEOUT", "tiempo de espera agotado descargando un artefacto del análisis");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException) throw new VideoServiceException(0, "TIMEOUT", "tiempo de espera agotado descargando un artefacto del análisis");
            throw new VideoServiceException(0, "NETWORK_ERROR", "no se pudo descargar un artefacto del análisis");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "INTERRUPTED", "descarga de un artefacto del análisis interrumpida");
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* ya se descarta la conexión */ }
            }
        }
    }

    private static long remaining(long deadline) { return Math.max(1, deadline - System.nanoTime()); }

    /** Solo pruebas: sustituye la resolución DNS de {@link ArtifactUrlPolicy}. */
    void resolver(ArtifactUrlPolicy.Resolver r) { this.resolver = r; }

    @PreDestroy
    void close() { reader.shutdownNow(); }
}
