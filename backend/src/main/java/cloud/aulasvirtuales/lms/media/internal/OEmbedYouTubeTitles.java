package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** GET a oEmbed sin seguir redirecciones, con límite de tiempo y de tamaño de respuesta (spec §5). */
@Component
class OEmbedYouTubeTitles implements YouTubeTitles {

    private static final Logger log = LoggerFactory.getLogger(OEmbedYouTubeTitles.class);
    private static final int MAX_BODY = 64 * 1024;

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
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                if (response.statusCode() != 200) return Optional.empty();
                byte[] body = in.readNBytes(MAX_BODY + 1);
                if (body.length > MAX_BODY) return Optional.empty();
                String title = mapper.readTree(body).path("title").asString("").strip();
                if (title.isEmpty()) return Optional.empty();
                return Optional.of(MediaService.truncate(title));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            log.info("oEmbed de YouTube no disponible ({}): se usa el título por defecto", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
