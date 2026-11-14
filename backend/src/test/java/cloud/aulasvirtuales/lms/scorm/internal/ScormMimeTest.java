package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Tipo MIME de los archivos de un paquete por extensión. El Worker de contenido ({@code test/mime.test.ts}, Tarea 10) fija el mismo
 * vector: si cambia aquí, cambia allí.
 */
class ScormMimeTest {

    static final Map<String, String> VECTOR = new LinkedHashMap<>();

    static {
        VECTOR.put("index.html", "text/html");
        VECTOR.put("m1/pagina.htm", "text/html");
        VECTOR.put("js/app.js", "text/javascript");
        VECTOR.put("js/modulo.mjs", "text/javascript");
        VECTOR.put("css/estilo.css", "text/css");
        VECTOR.put("datos.json", "application/json");
        VECTOR.put("imsmanifest.xml", "application/xml");
        VECTOR.put("esquema.xsd", "application/xml");
        VECTOR.put("img/logo.svg", "image/svg+xml");
        VECTOR.put("img/a.png", "image/png");
        VECTOR.put("img/b.jpg", "image/jpeg");
        VECTOR.put("img/c.jpeg", "image/jpeg");
        VECTOR.put("img/d.gif", "image/gif");
        VECTOR.put("img/e.webp", "image/webp");
        VECTOR.put("img/f.avif", "image/avif");
        VECTOR.put("favicon.ico", "image/x-icon");
        VECTOR.put("video/clase.mp4", "video/mp4");
        VECTOR.put("video/clase.webm", "video/webm");
        VECTOR.put("video/clase.m4v", "video/mp4");
        VECTOR.put("video/clase.mov", "video/quicktime");
        VECTOR.put("video/clase.ogv", "video/ogg");
        VECTOR.put("audio/voz.mp3", "audio/mpeg");
        VECTOR.put("audio/voz.m4a", "audio/mp4");
        VECTOR.put("audio/voz.aac", "audio/aac");
        VECTOR.put("audio/voz.wav", "audio/wav");
        VECTOR.put("audio/voz.ogg", "audio/ogg");
        VECTOR.put("fuentes/a.woff", "font/woff");
        VECTOR.put("fuentes/a.woff2", "font/woff2");
        VECTOR.put("fuentes/a.ttf", "font/ttf");
        VECTOR.put("fuentes/a.otf", "font/otf");
        VECTOR.put("docs/guia.pdf", "application/pdf");
        VECTOR.put("leeme.txt", "text/plain; charset=utf-8");
        VECTOR.put("subtitulos/es.vtt", "text/vtt");
        VECTOR.put("viejo/anim.swf", "application/x-shockwave-flash");
        VECTOR.put("motor.wasm", "application/wasm");
        // mayúsculas, sin extensión, desconocida, punto en la carpeta y archivo oculto
        VECTOR.put("M1/INDEX.HTML", "text/html");
        VECTOR.put("Img/Foto.JPG", "image/jpeg");
        VECTOR.put("LICENSE", "application/octet-stream");
        VECTOR.put("datos.bin", "application/octet-stream");
        VECTOR.put("lib.v2/README", "application/octet-stream");
        VECTOR.put(".htaccess", "application/octet-stream");
        VECTOR.put("final.", "application/octet-stream");
    }

    @Test
    void vectorSharedWithTheWorker() {
        VECTOR.forEach((path, type) -> assertThat(ScormMime.typeOf(path)).as(path).isEqualTo(type));
    }
}
