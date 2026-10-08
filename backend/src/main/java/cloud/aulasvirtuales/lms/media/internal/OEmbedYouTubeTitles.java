package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** GET a oEmbed sin seguir redirecciones, con límite de tiempo y de tamaño de respuesta (spec §5). */
@Component
class OEmbedYouTubeTitles implements YouTubeTitles {

    private static final Logger log = LoggerFactory.getLogger(OEmbedYouTubeTitles.class);
    private static final int MAX_BODY = 64 * 1024;
    private static final Pattern CONTROL = Pattern.compile("\\p{Cc}");

    private final YouTubeProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    OEmbedYouTubeTitles(YouTubeProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.timeout()).build();
    }

    @Override
    public Optional<String> title(YouTubeLink link) {
        if (!props.oembedEnabled()) return Optional.empty();
        URI uri = URI.create(props.oembedUrl() + "?format=json&url=" + URLEncoder.encode(link.watchUrl(), StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(props.timeout()).header("Accept", "application/json").GET().build();
        AtomicReference<InputStream> opened = new AtomicReference<>();
        CompletableFuture<Optional<String>> call = http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .thenApplyAsync(response -> {
                    opened.set(response.body());
                    return read(response);
                })
                .orTimeout(props.timeout().toMillis(), TimeUnit.MILLISECONDS);
        try {
            return call.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException | RuntimeException e) {
            Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            log.info("oEmbed de YouTube no disponible ({}): se usa el título por defecto", cause.getClass().getSimpleName());
            return Optional.empty();
        } finally {
            // El límite de tiempo cubre cabeceras y cuerpo: al vencer se cierra el flujo para liberar la lectura bloqueada.
            call.cancel(true);
            closeQuietly(opened.get());
        }
    }

    private Optional<String> read(HttpResponse<InputStream> response) {
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) return Optional.empty();
            byte[] body = in.readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) return Optional.empty();
            String title = CONTROL.matcher(mapper.readTree(body).path("title").asString("")).replaceAll(" ").strip();
            return title.isEmpty() ? Optional.empty() : Optional.of(MediaService.truncate(title));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) return;
        try { in.close(); } catch (IOException ignored) { /* ya se descarta la respuesta */ }
    }
}
