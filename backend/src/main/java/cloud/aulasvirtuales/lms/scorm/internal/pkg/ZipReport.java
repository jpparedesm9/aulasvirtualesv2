package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Un {@code .zip} aceptado: la carpeta raíz que envuelve todo ({@code ""} o {@code "MiCurso/"}), sus archivos (sin carpetas ni
 * {@code __MACOSX/}), con {@code imsmanifest.xml} entre ellos, y la suma de sus tamaños declarados.
 */
public record ZipReport(String rootPrefix, List<ZipItem> files, long declaredUnzippedBytes) {

    public static final String MANIFEST = "imsmanifest.xml";

    public ZipReport {
        files = List.copyOf(files);
    }

    /** La entrada de {@code imsmanifest.xml}. */
    public ZipItem manifest() {
        return files.stream().filter(f -> f.path().equals(MANIFEST)).findFirst().orElseThrow();
    }

    /** Las rutas de los archivos, para {@link ManifestParser#parse}. */
    public Set<String> paths() {
        Set<String> out = new LinkedHashSet<>();
        for (ZipItem f : files) out.add(f.path());
        return out;
    }
}
