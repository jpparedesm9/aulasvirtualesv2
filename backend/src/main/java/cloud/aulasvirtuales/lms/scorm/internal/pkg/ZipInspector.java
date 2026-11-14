package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

/**
 * Valida un {@code .zip} por su directorio central (commons-compress, ★ decisión 7: enlaces simbólicos por modo unix y ZIP64), sin
 * descomprimir nada. Orden de comprobación: {@code not-zip} → {@code too-many-files} → {@code unsafe-path} → {@code too-large} →
 * manifiesto ({@code no-manifest}, o {@code unsupported} si es AICC).
 *
 * <p>Antes de que commons-compress cargue el directorio central en memoria se recorren sus cabeceras para contarlas: un {@code .zip}
 * de 1 GiB puede declarar millones de entradas mínimas (o nombres y extras de 64 KiB cada uno) y agotar la memoria de la réplica. Ese
 * recorrido corta en {@code too-many-files} y en {@code too-large} si el directorio pasa de {@value #MAX_CENTRAL_DIRECTORY_BYTES} bytes, y
 * falla cerrado ({@code not-zip}) si no cuadra con el fin de directorio.
 *
 * <p>Las rutas ({@link ZipItem#path}) van en Unicode NFC, como las que resuelve {@link LaunchPaths#decodeStrict}: dos nombres que solo
 * difieren en la normalización son un duplicado.
 */
public final class ZipInspector {

    /** Bytes de un nombre (UTF-8): la clave de R2 admite 1024 y lleva delante {@code t/<tenant>/scorm/<paquete>/}. */
    static final int MAX_NAME_BYTES = 900;
    /** Directorio central: 20 000 entradas con nombres de 900 bytes y extras normales caben de sobra. */
    static final long MAX_CENTRAL_DIRECTORY_BYTES = 64L * 1024 * 1024;
    private static final String MAC_RESOURCE_FORKS = "__MACOSX/";

    private static final int EOCD_SIG = 0x06054b50;
    private static final int EOCD_SIZE = 22;
    private static final int ZIP64_LOCATOR_SIG = 0x07064b50;
    private static final int ZIP64_LOCATOR_SIZE = 20;
    private static final int ZIP64_EOCD_SIG = 0x06064b50;
    private static final int CFH_SIG = 0x02014b50;
    private static final int CFH_SIZE = 46;

    private ZipInspector() { }

    public static ZipReport inspect(Path zip, ZipLimits limits) throws PackageFailure {
        scanCentralDirectory(zip, limits.maxEntries());
        List<ZipArchiveEntry> entries = new ArrayList<>();
        try (ZipFile file = open(zip)) {
            for (ZipArchiveEntry e : Collections.list(file.getEntries())) {
                if (!e.isDirectory() && !isDirectoryName(e.getName()) && (!file.canReadEntryData(e) || e.getSize() < 0)) {
                    throw new PackageFailure(Reason.NOT_ZIP,
                            "entrada ilegible (cifrada o método no soportado): " + printable(e.getName()));
                }
                entries.add(e);
            }
        } catch (IOException | RuntimeException e) {
            throw new PackageFailure(Reason.NOT_ZIP, e.getMessage(), e);
        }
        if (entries.size() > limits.maxEntries()) throw new PackageFailure(Reason.TOO_MANY_FILES, entries.size() + " entradas");

        // unsafe-path
        List<ZipArchiveEntry> fileEntries = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ZipArchiveEntry e : entries) {
            String name = e.getName();
            String normalized = Normalizer.normalize(name.replace('\\', '/'), Normalizer.Form.NFC);
            boolean directory = e.isDirectory() || normalized.endsWith("/");
            if (e.isUnixSymlink()) throw new PackageFailure(Reason.UNSAFE_PATH, "enlace simbólico: " + printable(name));
            if (name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
                throw new PackageFailure(Reason.UNSAFE_PATH, "nombre de más de " + MAX_NAME_BYTES + " bytes");
            }
            String path = directory ? normalized.substring(0, normalized.length() - 1) : normalized;
            String problem = unsafe(path);
            if (problem != null) throw new PackageFailure(Reason.UNSAFE_PATH, problem + ": " + printable(name));
            if (directory) continue;
            if (!seen.add(path)) throw new PackageFailure(Reason.UNSAFE_PATH, "nombre duplicado: " + printable(path));
            fileEntries.add(e);
            paths.add(path);
        }

        // too-large: Σ declarado y relación por entrada
        long total = 0;
        for (ZipArchiveEntry e : fileEntries) {
            long size = e.getSize();
            total += size;
            if (total > limits.maxUnzippedBytes() || total < 0) {
                throw new PackageFailure(Reason.TOO_LARGE, "más de " + limits.maxUnzippedBytes() + " bytes descomprimidos");
            }
            long compressed = e.getCompressedSize();
            if (size > limits.ratioFloorBytes()
                    && (compressed <= 0 || (compressed < Long.MAX_VALUE / limits.maxRatio() && size > compressed * limits.maxRatio()))) {
                throw new PackageFailure(Reason.TOO_LARGE,
                        "relación de compresión de más de " + limits.maxRatio() + ":1: " + printable(e.getName()));
            }
        }

        // manifiesto: en la raíz o en la única carpeta raíz (sin contar __MACOSX/)
        String prefix = rootPrefix(paths);
        if (prefix == null) {
            boolean aicc = paths.stream().map(p -> p.toLowerCase(Locale.ROOT)).anyMatch(p -> p.endsWith(".crs") || p.endsWith(".au"));
            if (aicc) throw new PackageFailure(Reason.UNSUPPORTED, "AICC");
            throw new PackageFailure(Reason.NO_MANIFEST, null);
        }
        List<ZipItem> items = new ArrayList<>();
        long kept = 0;
        for (int i = 0; i < fileEntries.size(); i++) {
            String path = paths.get(i);
            if (!path.startsWith(prefix) || path.startsWith(MAC_RESOURCE_FORKS)) continue;
            ZipArchiveEntry e = fileEntries.get(i);
            items.add(new ZipItem(e.getName(), path.substring(prefix.length()), e.getSize(), e.getCompressedSize()));
            kept += e.getSize();
        }
        return new ZipReport(prefix, items, kept);
    }

    /**
     * Abre el {@code .zip} como lo lee {@link #inspect}: nombres en UTF-8 (con los extras Unicode), directorio central como única fuente
     * (sin leer de antemano las cabeceras locales). Quien extrae lo abre igual para que {@link ZipItem#zipName()} resuelva la misma entrada.
     */
    public static ZipFile open(Path zip) throws IOException {
        return ZipFile.builder().setPath(zip).setCharset(StandardCharsets.UTF_8).setUseUnicodeExtraFields(true)
                .setIgnoreLocalFileHeader(true).get();
    }

    private static boolean isDirectoryName(String name) {
        return name.endsWith("/") || name.endsWith("\\");
    }

    /**
     * {@code ""} si el manifiesto está en la raíz; {@code "D/"} si todo va dentro de una sola carpeta {@code D} que lo tiene; si no,
     * null.
     */
    private static String rootPrefix(List<String> paths) {
        if (paths.contains(ZipReport.MANIFEST)) return "";
        String root = null;
        for (String p : paths) {
            if (p.startsWith(MAC_RESOURCE_FORKS)) continue;
            int slash = p.indexOf('/');
            if (slash < 0) return null;
            String top = p.substring(0, slash + 1);
            if (root == null) root = top;
            else if (!root.equals(top)) return null;
        }
        return root != null && paths.contains(root + ZipReport.MANIFEST) ? root : null;
    }

    /** El problema de una ruta ya normalizada, o null: absoluta, unidad de Windows, segmentos vacíos, {@code .}/{@code ..}, controles. */
    private static String unsafe(String path) {
        if (path.isEmpty()) return "nombre vacío";
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) return "carácter de control";
        }
        if (path.startsWith("/")) return "ruta absoluta";
        if (path.length() >= 2 && path.charAt(1) == ':' && Character.isLetter(path.charAt(0))) return "unidad de Windows";
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty()) return "segmento vacío";
            if (segment.equals(".") || segment.equals("..")) return "segmento " + segment;
        }
        return null;
    }

    /** El nombre para el registro: como mucho 200 caracteres y los de control como {@code \\uXXXX}. */
    static String printable(String name) {
        StringBuilder sb = new StringBuilder();
        name.codePoints().limit(200).forEach(c -> {
            if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) sb.append(String.format("\\u%04x", c));
            else sb.appendCodePoint(c);
        });
        return sb.toString();
    }

    // ------------------------------------------------------------------ recuento previo del directorio central

    /**
     * Recuenta el directorio central antes de que commons-compress lo cargue, y falla cerrado: lo que no cuadra es {@code not-zip}.
     *
     * <ul>
     *   <li>Fin de directorio (EOCD) y, si hay localizador ZIP64, el registro ZIP64; un localizador o registro ZIP64 inválido →
     *       {@code not-zip}.</li>
     *   <li>Un total declarado de más de {@code maxEntries} → {@code too-many-files}; un tamaño declarado de más de
     *       {@value #MAX_CENTRAL_DIRECTORY_BYTES} bytes → {@code too-large}.</li>
     *   <li>Inicio del directorio: el desplazamiento guardado si ahí hay una cabecera central; si no (bytes antepuestos, que
     *       commons-compress corrige por su cuenta), el fin de directorio (o el registro ZIP64) menos el tamaño del directorio; si
     *       tampoco hay cabecera ahí → {@code not-zip}.</li>
     *   <li>Recorre las cabeceras cortando en {@code too-many-files} y {@code too-large}; un recuento distinto del total declarado →
     *       {@code not-zip}. Así commons-compress solo carga un directorio ya contado.</li>
     * </ul>
     */
    static void scanCentralDirectory(Path zip, int maxEntries) throws PackageFailure {
        try (FileChannel ch = FileChannel.open(zip, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size < EOCD_SIZE) throw notZip("demasiado pequeño");
            int tailLength = (int) Math.min(size, EOCD_SIZE + 0xFFFF);
            ByteBuffer tail = read(ch, size - tailLength, tailLength);
            int eocd = -1;
            for (int i = tailLength - EOCD_SIZE; i >= 0; i--) {
                if (tail.getInt(i) == EOCD_SIG) {
                    eocd = i;
                    break;
                }
            }
            if (eocd < 0) throw notZip("sin fin de directorio central");
            long eocdOffset = size - tailLength + eocd;
            long declaredEntries = Short.toUnsignedInt(tail.getShort(eocd + 10));
            long cdSize = Integer.toUnsignedLong(tail.getInt(eocd + 12));
            long cdOffset = Integer.toUnsignedLong(tail.getInt(eocd + 16));
            long cdEnd = eocdOffset;
            if (eocdOffset >= ZIP64_LOCATOR_SIZE) {
                ByteBuffer locator = read(ch, eocdOffset - ZIP64_LOCATOR_SIZE, ZIP64_LOCATOR_SIZE);
                if (locator.getInt(0) == ZIP64_LOCATOR_SIG) {
                    long zip64Eocd = locator.getLong(8);
                    if (zip64Eocd < 0 || zip64Eocd > eocdOffset - ZIP64_LOCATOR_SIZE - 56) throw notZip("localizador ZIP64 inválido");
                    ByteBuffer record = read(ch, zip64Eocd, 56);
                    if (record.getInt(0) != ZIP64_EOCD_SIG) throw notZip("registro ZIP64 inválido");
                    declaredEntries = record.getLong(32);
                    cdSize = record.getLong(40);
                    cdOffset = record.getLong(48);
                    cdEnd = zip64Eocd;
                }
            }
            if (declaredEntries < 0 || declaredEntries > maxEntries) {
                throw new PackageFailure(Reason.TOO_MANY_FILES, "declara " + Long.toUnsignedString(declaredEntries) + " entradas");
            }
            if (cdSize < 0 || cdSize > MAX_CENTRAL_DIRECTORY_BYTES) {
                throw new PackageFailure(Reason.TOO_LARGE, "directorio central de más de " + MAX_CENTRAL_DIRECTORY_BYTES + " bytes");
            }
            long start;
            if (headerAt(ch, cdOffset, size)) start = cdOffset;
            else if (headerAt(ch, cdEnd - cdSize, size)) start = cdEnd - cdSize;
            else if (declaredEntries == 0) return; // .zip vacío
            else throw notZip("el directorio central no está donde dice el fin de directorio");

            long pos = start;
            long count = 0;
            ByteBuffer header = ByteBuffer.allocate(CFH_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            while (pos + CFH_SIZE <= size) {
                header.clear();
                if (readFully(ch, header, pos) < CFH_SIZE || header.getInt(0) != CFH_SIG) break;
                if (++count > maxEntries) throw new PackageFailure(Reason.TOO_MANY_FILES, "más de " + maxEntries + " entradas");
                int nameLength = Short.toUnsignedInt(header.getShort(28));
                int extraLength = Short.toUnsignedInt(header.getShort(30));
                int commentLength = Short.toUnsignedInt(header.getShort(32));
                pos += CFH_SIZE + nameLength + extraLength + commentLength;
                if (pos - start > MAX_CENTRAL_DIRECTORY_BYTES) {
                    throw new PackageFailure(Reason.TOO_LARGE, "directorio central de más de " + MAX_CENTRAL_DIRECTORY_BYTES + " bytes");
                }
            }
            if (count != declaredEntries) throw notZip(count + " cabeceras centrales y " + declaredEntries + " declaradas");
        } catch (IOException e) {
            throw new PackageFailure(Reason.NOT_ZIP, e.getMessage(), e);
        }
    }

    private static boolean headerAt(FileChannel ch, long position, long size) throws IOException {
        if (position < 0 || position + CFH_SIZE > size) return false;
        ByteBuffer sig = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        return readFully(ch, sig, position) == 4 && sig.getInt(0) == CFH_SIG;
    }

    private static PackageFailure notZip(String detail) {
        return new PackageFailure(Reason.NOT_ZIP, detail);
    }

    private static ByteBuffer read(FileChannel ch, long position, int length) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        if (readFully(ch, buf, position) < length) throw new IOException("lectura corta");
        return buf;
    }

    private static int readFully(FileChannel ch, ByteBuffer buf, long position) throws IOException {
        int total = 0;
        while (buf.hasRemaining()) {
            int n = ch.read(buf, position + total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }
}
