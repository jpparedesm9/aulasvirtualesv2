package cloud.aulasvirtuales.lms.scorm.internal;

import java.util.Locale;
import java.util.Map;

/**
 * Tipo MIME de un archivo del paquete por su extensión (la del último segmento, en minúsculas); desconocida o sin extensión →
 * {@code application/octet-stream}. Es el {@code Content-Type} con que se guarda en R2 y con que lo sirven el Worker de contenido
 * ({@code mime.ts}, mismo vector de prueba) y la ruta de desarrollo.
 *
 * <p>El HTML va sin {@code charset}: decide el {@code <meta charset>} de la página (paquetes antiguos en Latin-1); con {@code nosniff}
 * el tipo no cambia.
 */
public final class ScormMime {

    static final String DEFAULT = "application/octet-stream";

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html"),
            Map.entry("htm", "text/html"),
            Map.entry("js", "text/javascript"),
            Map.entry("mjs", "text/javascript"),
            Map.entry("css", "text/css"),
            Map.entry("json", "application/json"),
            Map.entry("xml", "application/xml"),
            Map.entry("xsd", "application/xml"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("avif", "image/avif"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("mp4", "video/mp4"),
            Map.entry("webm", "video/webm"),
            Map.entry("m4v", "video/mp4"),
            Map.entry("mov", "video/quicktime"),
            Map.entry("ogv", "video/ogg"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("m4a", "audio/mp4"),
            Map.entry("aac", "audio/aac"),
            Map.entry("wav", "audio/wav"),
            Map.entry("ogg", "audio/ogg"),
            Map.entry("woff", "font/woff"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("ttf", "font/ttf"),
            Map.entry("otf", "font/otf"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("txt", "text/plain; charset=utf-8"),
            Map.entry("vtt", "text/vtt"),
            Map.entry("swf", "application/x-shockwave-flash"),
            Map.entry("wasm", "application/wasm"));

    private ScormMime() { }

    public static String typeOf(String path) {
        if (path == null) return DEFAULT;
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return DEFAULT;
        return TYPES.getOrDefault(name.substring(dot + 1).toLowerCase(Locale.ROOT), DEFAULT);
    }
}
