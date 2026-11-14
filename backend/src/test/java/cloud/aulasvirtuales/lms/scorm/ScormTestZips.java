package cloud.aulasvirtuales.lms.scorm;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.zip.Zip64Mode;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

/**
 * Paquetes de prueba: {@link #zip} comprime una carpeta de {@code src/test/resources/scorm/} (con sus entradas de carpeta, como
 * «Comprimir» del sistema) y {@link #crafted} arma un {@code .zip} entrada por entrada, con nombres que una herramienta normal no
 * escribiría ({@code ..}, absolutos, {@code \}, duplicados, enlaces simbólicos por modo unix {@code 0120777}). Los archivos son
 * temporales.
 */
public final class ScormTestZips {

    /** Una entrada armada a mano: si {@code symlink}, {@code content} es el destino del enlace. */
    public record Crafted(String name, byte[] content, boolean symlink) {

        public static Crafted file(String name, byte[] content) { return new Crafted(name, content, false); }

        public static Crafted file(String name, String content) { return file(name, content.getBytes(StandardCharsets.UTF_8)); }

        public static Crafted link(String name, String target) {
            return new Crafted(name, target.getBytes(StandardCharsets.UTF_8), true);
        }
    }

    private ScormTestZips() { }

    /** La carpeta {@code scorm/<folder>} de los recursos de prueba. */
    public static Path folder(String folder) {
        URL url = ScormTestZips.class.getResource("/scorm/" + folder);
        if (url == null) throw new IllegalArgumentException("No existe el paquete de prueba " + folder);
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Rutas de los archivos de la carpeta, relativas a ella y con {@code /}. */
    public static Set<String> files(String folder) {
        Path root = folder(folder);
        try (Stream<Path> walk = Files.walk(root)) {
            Set<String> out = new TreeSet<>();
            walk.filter(Files::isRegularFile).forEach(p -> out.add(relative(root, p)));
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Comprime la carpeta {@code scorm/<folder>}: su contenido queda en la raíz del {@code .zip}. */
    public static Path zip(String folder) {
        Path root = folder(folder);
        Path zip = temp();
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip); Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted().toList()) {
                if (p.equals(root)) continue;
                String name = relative(root, p) + (Files.isDirectory(p) ? "/" : "");
                out.putArchiveEntry(new ZipArchiveEntry(name));
                if (Files.isRegularFile(p)) Files.copy(p, out);
                out.closeArchiveEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return zip;
    }

    /** Un {@code .zip} con estas entradas, en este orden y sin ninguna comprobación. */
    public static Path crafted(List<Crafted> entries) {
        return crafted(entries, false);
    }

    /** Como {@link #crafted(List)}; con {@code zip64}, escribe siempre los registros ZIP64 (fin de directorio y extras). */
    public static Path crafted(List<Crafted> entries, boolean zip64) {
        Path zip = temp();
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip)) {
            if (zip64) out.setUseZip64(Zip64Mode.Always);
            for (Crafted c : entries) {
                int mode = c.symlink() ? 0120777 : c.name().endsWith("/") ? 040755 : 0100644;
                out.putArchiveEntry(verbatim(c.name(), mode));
                out.write(c.content());
                out.closeArchiveEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return zip;
    }

    /**
     * Una entrada «hecha en unix» con el nombre tal cual: commons-compress cambia {@code \} por {@code /} en las entradas de
     * plataforma FAT (la de por defecto), y aquí hace falta escribir el {@code \} para probar la normalización propia.
     */
    private static ZipArchiveEntry verbatim(String name, int mode) {
        return new ZipArchiveEntry(name) {
            {
                setUnixMode(mode);
                setName(name);
            }
        };
    }

    /** Una copia del {@code .zip} con estos bytes delante (como un autoextraíble), sin corregir sus desplazamientos. */
    public static Path prepend(Path zip, byte[] prefix) {
        Path out = temp();
        try {
            byte[] body = Files.readAllBytes(zip);
            byte[] all = new byte[prefix.length + body.length];
            System.arraycopy(prefix, 0, all, 0, prefix.length);
            System.arraycopy(body, 0, all, prefix.length, body.length);
            Files.write(out, all);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** Un archivo que no es un {@code .zip}. */
    public static Path notAZip() {
        Path file = temp();
        try (OutputStream out = Files.newOutputStream(file)) {
            out.write("esto no es un zip, aunque se llame así".getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return file;
    }

    private static String relative(Path root, Path p) {
        return root.relativize(p).toString().replace('\\', '/');
    }

    private static Path temp() {
        try {
            Path file = Files.createTempFile("scorm-", ".zip");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
