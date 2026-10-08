package cloud.aulasvirtuales.lms.media.internal;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Cliente mínimo de la API de Bunny Stream (spec §5): cabecera AccessKey, sin redirecciones, límites de tiempo y de tamaño de
 * respuesta. Ningún byte de vídeo pasa por aquí: solo metadatos.
 */
@Component
public class BunnyHttpClient {

    private static final int MAX_BODY = 256 * 1024;
    private static final Pattern GUID = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern LIBRARY = Pattern.compile("^[0-9]{1,12}$");

    private final BunnyProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public BunnyHttpClient(BunnyProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    public String createCollection(BunnyConfig c, String name) {
        return guidOf(send(c, "POST", "/collections", Map.of("name", name)));
    }

    /** Consulta barata que valida biblioteca y clave API («Probar conexión»). */
    public long countCollections(BunnyConfig c) {
        return send(c, "GET", "/collections?page=1&itemsPerPage=1", null).path("totalItems").asLong(0);
    }

    public String createVideo(BunnyConfig c, String title, String collectionId) {
        Map<String, String> body = collectionId == null || collectionId.isBlank()
                ? Map.of("title", title) : Map.of("title", title, "collectionId", collectionId);
        return guidOf(send(c, "POST", "/videos", body));
    }

    public Optional<BunnyVideo> getVideo(BunnyConfig c, String guid) {
        try {
            JsonNode n = send(c, "GET", "/videos/" + requireGuid(guid), null);
            return Optional.of(new BunnyVideo(n.path("guid").asString(guid), n.path("status").asInt(-1), n.path("length").asInt(0),
                    n.path("storageSize").asLong(0), n.path("encodeProgress").asInt(0), n.path("thumbnailFileName").asString("")));
        } catch (BunnyException e) {
            if (e.status() == 404) return Optional.empty();
            throw e;
        }
    }

    /** Borrar algo que ya no existe cuenta como hecho (la cola de borrados reintenta sin miedo). */
    public void deleteVideo(BunnyConfig c, String guid) {
        try {
            send(c, "DELETE", "/videos/" + requireGuid(guid), null);
        } catch (BunnyException e) {
            if (e.status() != 404) throw e;
        }
    }

    private JsonNode send(BunnyConfig c, String method, String path, Object body) {
        if (!LIBRARY.matcher(c.libraryId()).matches()) throw new BunnyException(0, "id de biblioteca no válido");
        URI uri = URI.create(props.apiBaseUrl().replaceAll("/+$", "") + "/library/" + c.libraryId() + path);
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout())
                .header("AccessKey", c.apiKey()).header("Accept", "application/json");
        try {
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            HttpResponse<InputStream> r = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = r.body()) {
                if (r.statusCode() < 200 || r.statusCode() >= 300) throw new BunnyException(r.statusCode(), "Bunny respondió HTTP " + r.statusCode());
                byte[] bytes = in.readNBytes(MAX_BODY + 1);
                if (bytes.length > MAX_BODY) throw new BunnyException(r.statusCode(), "respuesta de Bunny demasiado grande");
                return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
            }
        } catch (HttpTimeoutException e) {
            throw new BunnyException(0, "tiempo de espera agotado con Bunny");
        } catch (IOException e) {
            throw new BunnyException(0, "sin conexión con Bunny (" + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BunnyException(0, "petición a Bunny interrumpida");
        } catch (JacksonException e) {
            throw new BunnyException(0, "respuesta de Bunny no válida");
        }
    }

    private static String guidOf(JsonNode n) {
        String guid = n.path("guid").asString("");
        if (!GUID.matcher(guid).matches()) throw new BunnyException(0, "Bunny no devolvió un identificador válido");
        return guid;
    }

    private static String requireGuid(String guid) {
        if (guid == null || !GUID.matcher(guid).matches()) throw new BunnyException(0, "identificador de vídeo no válido");
        return guid;
    }
}
