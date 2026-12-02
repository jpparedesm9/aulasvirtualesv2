package cloud.aulasvirtuales.lms.media.internal.videoservice;

import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.Analysis;
import com.kiwikoders.video.model.ArtifactKind;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Lectura y validación de los artefactos de un análisis (spec VIDEO_SERVICE §2.8 y §3.9, paso 2). Solo HTTP: llamarlo <b>fuera</b> de toda
 * transacción. {@code GET /v1/videos/<id>/analysis?arev=<arev>} y descarga (SDK, sin credenciales) de {@code knowledge.json} (obligatorio),
 * {@code chunks.jsonl} (obligatorio) y {@code knowledge.md} (opcional) con los topes de {@code app.media.videoservice.knowledge}. Un
 * {@code knowledge.json} de otro vídeo, de otro {@code arev} o de otro {@code schemaVersion} se rechaza entero; las líneas inválidas de
 * {@code chunks.jsonl} se descartan y se cuentan. Las URLs prefirmadas y los cuerpos nunca salen de aquí (ni en mensajes ni en logs).
 */
@Component
public class VideoKnowledgeIngest {

    /** Valores de {@code kind} de un chunk (spec §2.8; CHECK de {@code media_video_chunk.kind}). */
    static final Set<String> KINDS = Set.of("transcript", "visual", "chapter", "summary", "concept");
    /** {@code numeric(10,3)}: lo que no cabe se rechaza aquí y no en la escritura. */
    static final double MAX_SEC = 9_999_999.999;
    private static final int MAX_CHUNK_ID = 200;
    private static final int MAX_LANG = 32;

    /**
     * Class: IngestException
     *
     * Ingest failure. Fixed message, no URLs. {@link #transientFailure()} (ruling R14, a deviation from the letter of §3.9): network,
     * timeout, HTTP 5xx or 429 from the service or the artifact store, and the ComputeHub blocks {@code 402 TENANT_SUSPENDED} and
     * {@code 403 SERVICE_DISABLED} do NOT count towards {@code analysis_ingest_failures} (an outage or a suspension must not make the
     * ingest impossible); validation, caps, a rejected URL and every other 4xx do count.
     */
    public static final class IngestException extends RuntimeException {
        private final boolean transientFailure;

        IngestException(String message) { this(message, false); }

        IngestException(String message, boolean transientFailure) {
            super(message, null, false, false);
            this.transientFailure = transientFailure;
        }

        public boolean transientFailure() { return transientFailure; }
    }

    /** Artefactos validados de un {@code arev}: el conocimiento, el Markdown (o null) y los chunks válidos con el recuento de los descartados. */
    public record Fetched(KnowledgeDoc doc, String markdown, List<ChunkLine> chunks, int invalidLines) { }

    private final VideoServiceClients clients;
    private final VideoServiceProperties props;
    private final ObjectMapper mapper;

    public VideoKnowledgeIngest(VideoServiceClients clients, VideoServiceProperties props, ObjectMapper mapper) {
        this.clients = clients;
        this.props = props;
        this.mapper = mapper;
    }

    /**
     * Artefactos del análisis {@code arev} del vídeo {@code externalId}; vacío si aún no está listo ({@code 409 ANALYSIS_NOT_READY}) o no
     * existe ({@code 404}): se reintenta en el siguiente tick sin contar un fallo. Cualquier otro problema → {@link IngestException}.
     */
    public Optional<Fetched> fetch(VideoServiceConfig c, String externalId, int arev) {
        Optional<Analysis> found;
        try {
            found = clients.call(c, client -> client.findAnalysis(externalId, arev));      // 404 y 409 ANALYSIS_NOT_READY → vacío
        } catch (VideoServiceException e) {
            throw new IngestException("lectura del análisis fallida: " + e.status() + " " + e.code(), waits(e));
        }
        if (found.isEmpty()) return Optional.empty();
        Analysis a = found.get();
        if (!"ready".equals(a.status())) return Optional.empty();
        if (a.arev() != arev) throw new IngestException("el análisis devuelto es de otro arev");
        if (a.id() == null || a.id().isBlank() || a.id().length() > 128) throw new IngestException("el análisis no trae un id válido");
        // las URLs prefirmadas no se registran: Analysis/Artifacts.toString() ya las ocultan, y el SDK las descarga sin ponerlas en sus errores
        Analysis.Artifacts art = a.artifacts();
        if (art == null || blankToNull(art.knowledge()) == null || blankToNull(art.chunks()) == null) {
            throw new IngestException("el análisis no trae knowledge.json o chunks.jsonl");
        }

        VideoServiceProperties.Knowledge caps = props.knowledge();
        KnowledgeDoc doc = knowledge(download(c, a, ArtifactKind.KNOWLEDGE, caps.maxKnowledgeBytes(), "knowledge.json"), a.id(), externalId, arev);
        byte[] chunkBytes = download(c, a, ArtifactKind.CHUNKS, caps.maxChunksBytes(), "chunks.jsonl");
        String markdown = blankToNull(art.markdown()) == null ? null
                : new String(download(c, a, ArtifactKind.MARKDOWN, caps.maxMarkdownBytes(), "knowledge.md"), StandardCharsets.UTF_8).replace("\u0000", "");
        List<ChunkLine> chunks = new ArrayList<>();
        int invalid = chunks(chunkBytes, externalId, arev, chunks);
        // un chunks.jsonl con contenido pero sin ninguna línea válida no sustituye a los chunks del arev anterior: cuenta como fallo
        if (chunks.isEmpty() && invalid > 0) throw new IngestException("chunks.jsonl sin líneas válidas");
        return Optional.of(new Fetched(doc, markdown, List.copyOf(chunks), invalid));
    }

    /**
     * Function: waits
     *
     * A failure that does not count towards the ingest failure budget: transient for the SDK (network, 5xx, 429) or a ComputeHub
     * block that is lifted from the hub (project suspended, video service turned off).
     *
     * Parameters:
     *   e - a failure from the video service SDK.
     *
     * Returns:
     *   True when the ingest should try again on a later tick without counting a failure.
     */
    private static boolean waits(VideoServiceException e) {
        return e.isTransient() || HubBlocks.waitsForTheHub(e);
    }

    /**
     * Descarga cruda con el SDK (sin credenciales, política de destino y plazo total {@code knowledge.downloadTimeout} del cliente, tope {@code max}
     * por llamada). {@code ARTIFACT_URL_*} y {@code ARTIFACT_TOO_LARGE} son definitivos; red, plazo, interrupción y {@code ARTIFACT_HTTP_<5xx|429>} (por el estado), transitorios.
     */
    private byte[] download(VideoServiceConfig c, Analysis analysis, ArtifactKind kind, long max, String name) {
        try {
            return clients.call(c, client -> client.downloadArtifact(analysis, kind, max));
        } catch (VideoServiceException e) {
            throw new IngestException(name + ": " + e.status() + " " + e.code(), waits(e));    // never the message: status and code are enough
        }
    }

    private static String blankToNull(String s) { return s == null || s.isEmpty() ? null : s; }

    /** {@code knowledge.json} → {@link KnowledgeDoc}, o {@link IngestException} si no es del vídeo, del {@code arev} o del esquema esperado. */
    KnowledgeDoc knowledge(byte[] bytes, String analysisId, String externalId, int arev) {
        JsonNode n;
        try {
            n = mapper.readTree(bytes);
        } catch (JacksonException e) {
            throw new IngestException("knowledge.json no es JSON válido");
        }
        if (n == null || !n.isObject()) throw new IngestException("knowledge.json no es un objeto");
        if (!(n.path("schemaVersion").isIntegralNumber() && n.path("schemaVersion").asLong() == 1)) {
            throw new IngestException("knowledge.json con schemaVersion no admitido");
        }
        if (!externalId.equals(n.path("videoId").asString(""))) throw new IngestException("knowledge.json de otro vídeo");
        if (!(n.path("arev").isIntegralNumber() && n.path("arev").asLong() == arev)) throw new IngestException("knowledge.json de otro arev");
        String outputLanguage = n.path("outputLanguage").asString("");
        if (outputLanguage.isBlank() || outputLanguage.length() > MAX_LANG) throw new IngestException("knowledge.json sin outputLanguage válido");
        String language = n.path("language").isString() ? n.path("language").asString() : null;
        if (language != null && language.length() > MAX_LANG) throw new IngestException("knowledge.json con language no válido");
        JsonNode duration = n.path("durationSec");
        if (!duration.isNumber() || !(duration.asDouble() > 0) || duration.asDouble() > MAX_SEC) throw new IngestException("knowledge.json sin durationSec válido");
        JsonNode summary = n.path("summary");
        if (!summary.isObject()) throw new IngestException("knowledge.json sin summary");
        JsonNode chapters = n.path("chapters");
        if (!chapters.isArray() || chapters.isEmpty()) throw new IngestException("knowledge.json sin capítulos");
        for (JsonNode ch : chapters) {
            if (!ch.isObject() || !ch.path("index").isIntegralNumber() || ch.path("index").asLong() < 1 || !ch.path("title").isString()
                    || !ch.path("startSec").isNumber() || !ch.path("endSec").isNumber()) {
                throw new IngestException("knowledge.json con un capítulo no válido");
            }
        }
        JsonNode transcript = n.path("transcript");
        if (transcript.isMissingNode() || transcript.isNull()) transcript = mapper.createObjectNode().set("segments", mapper.createArrayNode());
        if (!transcript.isObject() || !transcript.path("segments").isArray()) throw new IngestException("knowledge.json con transcript no válido");
        JsonNode inputs = n.path("inputs");
        return new KnowledgeDoc(analysisId, externalId, arev, language, outputLanguage, duration.asDouble(), summary, chapters,
                array(n, "concepts"), array(n, "highlights"), array(n, "questions"), transcript, inputs.isObject() ? inputs : null);
    }

    /** Array opcional del conocimiento: ausente o null → vacío; otro tipo → rechazo. */
    private JsonNode array(JsonNode n, String field) {
        JsonNode a = n.path(field);
        if (a.isMissingNode() || a.isNull()) return mapper.createArrayNode();
        if (!a.isArray()) throw new IngestException("knowledge.json con " + field + " no válido");
        return a;
    }

    /** Parte {@code chunks.jsonl} por líneas y añade a {@code out} las válidas (sin repetir {@code id}); devuelve cuántas se descartaron. */
    int chunks(byte[] bytes, String externalId, int arev, List<ChunkLine> out) {
        String prefix = externalId + ":a" + arev + ":";
        Set<String> seen = new HashSet<>();
        int invalid = 0;
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\n")) {
            if (line.isBlank()) continue;
            ChunkLine c = chunk(line, prefix, externalId, arev);
            if (c == null || !seen.add(c.chunkId())) invalid++;
            else out.add(c);
        }
        return invalid;
    }

    private ChunkLine chunk(String line, String prefix, String externalId, int arev) {
        JsonNode n;
        try {
            n = mapper.readTree(line);
        } catch (JacksonException e) {
            return null;
        }
        if (n == null || !n.isObject()) return null;
        String id = n.path("id").asString("");
        if (!id.startsWith(prefix) || id.length() == prefix.length() || id.length() > MAX_CHUNK_ID) return null;
        if (n.has("videoId") && !externalId.equals(n.path("videoId").asString(""))) return null;
        if (n.has("arev") && !(n.path("arev").isIntegralNumber() && n.path("arev").asLong() == arev)) return null;
        String kind = n.path("kind").asString("");
        if (!KINDS.contains(kind)) return null;
        JsonNode chapter = n.path("chapter");
        Integer chapterNo = null;
        if (!chapter.isMissingNode() && !chapter.isNull()) {
            if (!chapter.isIntegralNumber() || !chapter.canConvertToInt()) return null;
            chapterNo = chapter.asInt();
        }
        JsonNode start = n.path("startSec");
        JsonNode end = n.path("endSec");
        if (!start.isNumber() || !end.isNumber()) return null;
        double s = start.asDouble();
        double e = end.asDouble();
        // la columna guarda 3 decimales: el rango debe seguir siendo válido tras redondear (CHECK start_sec < end_sec)
        if (!(s >= 0) || !(e <= MAX_SEC) || Math.round(s * 1000) >= Math.round(e * 1000)) return null;
        if (!n.path("text").isString()) return null;
        String text = n.path("text").asString();
        if (text.isBlank() || text.indexOf('\u0000') >= 0) return null;
        String lang = n.path("lang").isString() ? n.path("lang").asString() : null;
        if (lang != null && lang.length() > MAX_LANG) return null;
        return new ChunkLine(id, kind, chapterNo, s, e, text, lang);
    }
}
