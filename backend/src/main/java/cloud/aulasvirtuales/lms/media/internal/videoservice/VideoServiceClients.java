package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfig;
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
 * Class: VideoServiceClients
 *
 * Shared HTTP client of the video service: no redirects (a redirect to another origin is never followed nor does it carry headers)
 * and the connect timeout {@code app.media.videoservice.connect-timeout}. The container closes it on shutdown. {@link #forConfig}
 * builds an SDK client on top of it for each call, since the configuration changes at runtime from the console.
 */
@Component
public class VideoServiceClients {

    static final String USER_AGENT = "aulasvirtuales-backend";

    private static final java.util.regex.Pattern SAFE_CODE = java.util.regex.Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");

    /** Cap on the body of each JSON response of the API (artifacts are downloaded by the SDK with the cap of each call). */
    static final long MAX_RESPONSE_BYTES = 256 * 1024;

    /** Same cap for the documents calls: the artifact list of a long document with many images exceeds 256 KiB. */
    static final long MAX_DOCUMENT_RESPONSE_BYTES = 4 * 1024 * 1024;

    private final VideoServiceProperties props;
    private final HttpClient http;

    public VideoServiceClients(VideoServiceProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    public HttpClient http() { return http; }

    /**
     * Function: forConfig
     *
     * SDK client for {@code c}: a thin object with no state of its own. No retries (the queues and polls already retry). The
     * {@code request-timeout} is the TOTAL deadline, up to the last byte of the response. A body over {@value #MAX_RESPONSE_BYTES}
     * bytes gives {@code 0 RESPONSE_TOO_LARGE}, final and without the body in the message. Artifact downloads use an
     * {@link ArtifactPolicy} with the total deadline {@code knowledge.download-timeout}. The configured delivery origin is also
     * trusted; if it is not a valid http(s) origin it is ignored. The caller already checked the configuration is complete.
     *
     * Parameters:
     *
     *    c - Video service settings.
     *
     * Returns:
     *
     *    The client.
     *
     * Throws:
     *
     *    VideoServiceException {@code 0 CONFIG_INVALID} with a fixed message (never the key nor the URL) for an invalid base URL or key.
     */
    public VideoServiceClient forConfig(VideoServiceConfig c) {
        return build(c.apiBaseUrl(), c.apiKey(), MAX_RESPONSE_BYTES, c.deliveryOrigin());
    }

    private VideoServiceClient build(String apiBaseUrl, String apiKey, long maxResponseBytes, String trustedOrigin) {
        try {
            String base = apiBaseUrl.replaceAll("/+$", "");
            HttpRequest.newBuilder(URI.create(base + "/v1/videos")).header("Authorization", "Bearer " + apiKey);   // same validation as the SDK
            ArtifactPolicy.Builder policy = ArtifactPolicy.builder().timeout(props.knowledge().downloadTimeout());
            if (!trustedOrigin.isEmpty()) {
                try {
                    policy.trustOrigin(trustedOrigin);   // the API origin is already accepted by the SDK; the delivery may be http or private (staging)
                } catch (IllegalArgumentException ignored) {
                    // not an http(s) origin: it is not trusted, but that must not make every API call fail
                }
            }
            return VideoServiceClient.builder().httpClient(http).apiKey(apiKey).baseUrl(base).timeout(props.requestTimeout())
                    .maxResponseBytes(maxResponseBytes).maxRetries(0).userAgent(USER_AGENT).artifactPolicy(policy.build()).build();
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) {
            throw new VideoServiceException(0, "CONFIG_INVALID", "la URL o la clave API del servicio de vídeo no son válidas");
        }
    }

    /**
     * Function: call
     *
     * Runs {@code op} on the SDK client of {@code c} with a single exception type for the caller: a 2xx response the SDK cannot
     * read (broken JSON, unexpected types, or no body) becomes {@code 0 INVALID_RESPONSE} with a fixed message. Final for
     * {@code isTransient}; it never takes a batch down nor gives a 500.
     *
     * Parameters:
     *
     *    c  - Video service settings.
     *    op - Call to make.
     *
     * Returns:
     *
     *    The result of {@code op}, never null.
     *
     * Throws:
     *
     *    VideoServiceException with a sanitised code.
     */
    public <T> T call(VideoServiceConfig c, Function<VideoServiceClient, T> op) {
        return run(forConfig(c), op);
    }

    /**
     * Function: callDocuments
     *
     * Like {@link #call} for the documents key, with the response cap {@value #MAX_DOCUMENT_RESPONSE_BYTES}.
     *
     * Parameters:
     *
     *    c  - Documents settings.
     *    op - Call to make.
     *
     * Returns:
     *
     *    The result of {@code op}, never null.
     *
     * Throws:
     *
     *    VideoServiceException with a sanitised code.
     */
    public <T> T callDocuments(DocumentsConfig c, Function<VideoServiceClient, T> op) {
        return run(build(c.apiBaseUrl(), c.apiKey(), MAX_DOCUMENT_RESPONSE_BYTES, ""), op);
    }

    private static <T> T run(VideoServiceClient client, Function<VideoServiceClient, T> op) {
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
     * The {@code error.code} of the body reaches the SDK as is and from there {@code last_error}, audit, messages and logs: it only
     * passes if it matches {@code ^[A-Za-z0-9_.-]{1,64}$}. Otherwise (or if empty) it becomes {@code HTTP_<status>} with a fixed
     * message, no cause and no details. With status 0 only the SDK's own codes survive; anything else becomes {@code INVALID_RESPONSE}.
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
     * Function: safeDescription
     *
     * Log-safe text of a failure that may come from the SDK: its message may carry the host (network) or the {@code error.message}
     * of the body, so only status and code come out of a {@link VideoServiceException}; of anything else, only the class name.
     *
     * Parameters:
     *
     *    e - Failure.
     *
     * Returns:
     *
     *    The text to log.
     */
    public static String safeDescription(Throwable e) {
        if (e instanceof VideoServiceException v) return "VideoServiceException " + v.status() + " " + v.code();
        return e == null ? "?" : e.getClass().getSimpleName();
    }

    @PreDestroy
    public void close() { http.close(); }
}
