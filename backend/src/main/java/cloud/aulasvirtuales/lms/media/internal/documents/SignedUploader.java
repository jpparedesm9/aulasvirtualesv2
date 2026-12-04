package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.UploadTarget;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.Set;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Component;

/**
 * Class: SignedUploader
 *
 * Uploads the bytes of a file to the signed URL the service gives (the SDK does not do it). The URL is a credential: it is never
 * logged nor put in an exception message.
 */
@Component
class SignedUploader {

    /** The HTTP client sets these itself and refuses them as explicit headers. */
    private static final Set<String> RESTRICTED = Set.of("content-length", "host", "connection", "expect", "upgrade");

    private final VideoServiceClients clients;
    private final DocumentsProperties props;

    SignedUploader(VideoServiceClients clients, DocumentsProperties props) {
        this.clients = clients;
        this.props = props;
    }

    /**
     * Function: put
     *
     * {@code PUT} with exactly the signed headers, without following redirects.
     *
     * Parameters:
     *
     *    target     - Where and how to upload, as answered by the service.
     *    apiBaseUrl - Gateway URL: besides https, only its origin is accepted (local development).
     *    content    - The bytes.
     *    sizeBytes  - Their exact length.
     *
     * Throws:
     *
     *    VideoServiceException with a fixed message and the code {@code UPLOAD_URL_NOT_ALLOWED}, {@code UPLOAD_HTTP_<status>},
     *    {@code UPLOAD_TIMEOUT}, {@code UPLOAD_FAILED} or {@code UPLOAD_INTERRUPTED}.
     */
    void put(UploadTarget target, String apiBaseUrl, InputStreamSource content, long sizeBytes) {
        URI uri;
        HttpRequest.Builder request;
        try {
            uri = URI.create(target.url());
            if (!"https".equalsIgnoreCase(uri.getScheme()) && !origin(uri).equals(origin(URI.create(apiBaseUrl)))) {
                throw failure(0, "UPLOAD_URL_NOT_ALLOWED");
            }
            request = HttpRequest.newBuilder(uri).timeout(props.uploadTimeout())
                    .PUT(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofInputStream(() -> open(content)), sizeBytes));
            for (var h : target.headers().entrySet()) {
                if (!RESTRICTED.contains(h.getKey().toLowerCase(Locale.ROOT))) request.header(h.getKey(), h.getValue());
            }
        } catch (IllegalArgumentException | NullPointerException e) {
            throw failure(0, "UPLOAD_URL_NOT_ALLOWED");
        }
        int status;
        try {
            status = clients.http().send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (HttpTimeoutException e) {
            throw failure(0, "UPLOAD_TIMEOUT");
        } catch (IOException | RuntimeException e) {
            throw failure(0, "UPLOAD_FAILED");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure(0, "UPLOAD_INTERRUPTED");
        }
        if (status / 100 != 2) throw failure(status, "UPLOAD_HTTP_" + status);
    }

    private static InputStream open(InputStreamSource content) {
        try {
            return content.getInputStream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String origin(URI u) {
        if (u.getScheme() == null || u.getHost() == null) return "";
        return (u.getScheme() + "://" + u.getHost() + ":" + u.getPort()).toLowerCase(Locale.ROOT);
    }

    private static VideoServiceException failure(int status, String code) {
        return new VideoServiceException(status, code, "no se pudo subir el archivo");
    }
}
