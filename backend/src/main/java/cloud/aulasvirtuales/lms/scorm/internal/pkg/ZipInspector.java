package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
 * recorrido corta en {@code too-many-files} y en {@code too-large} si el directorio pasa de {@value #MAX_CENTRAL_DIRECTORY_BYTES} bytes.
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
        try (ZipFile file = ZipFile.builder().setPath(zip).setIgnoreLocalFileHeader(true).get()) {
            for (ZipArchiveEntry e : Collections.list(file.getEntries())) {
                if (!e.isDirectory() && !isDirectoryName(e.getName()) && (!file.canReadEntryData(e) || e.getSize() < 0)) {
                    throw new PackageFailure(Reason.NOT_ZIP, "entrada ilegible (cifrada o método no soportado): " + e.getName());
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
            String normalized = name.replace('\\', '/');
            boolean directory = e.isDirectory() || normalized.endsWith("/");
            if (e.isUnixSymlink()) throw new PackageFailure(Reason.UNSAFE_PATH, "enlace simbólico: " + name);
            if (name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
                throw new PackageFailure(Reason.UNSAFE_PATH, "nombre de más de " + MAX_NAME_BYTES + " bytes");
            }
            String path = directory ? normalized.substring(0, normalized.length() - 1) : normalized;
            String problem = unsafe(path);
            if (problem != null) throw new PackageFailure(Reason.UNSAFE_PATH, problem + ": " + printable(name));
            if (directory) continue;
            if (!seen.add(path)) throw new PackageFailure(Reason.UNSAFE_PATH, "nombre duplicado: " + path);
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
                throw new PackageFailure(Reason.TOO_LARGE, "relación de compresión de más de " + limits.maxRatio() + ":1: " + e.getName());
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

    private static boolean isDirectoryName(String name) {
        return name.endsWith("/") || name.endsWith("\\");
    }

    /** {@code ""} si el manifiesto está en la raíz; {@code "D/"} si todo va dentro de una sola carpeta {@code D} que lo tiene; si no, null. */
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

    private static String printable(String name) {
        StringBuilder sb = new StringBuilder();
        name.codePoints().limit(200).forEach(c -> {
            if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) sb.append(String.format("\\u%04x", c));
            else sb.appendCodePoint(c);
        });
        return sb.toString();
    }

    // ------------------------------------------------------------------ recuento previo del directorio central

    /**
     * Recorre las cabeceras del directorio central como lo hace commons-compress (desde el desplazamiento del fin de directorio, o del
     * de ZIP64 si hay localizador, mientras la firma sea la de una cabecera central) y corta en {@code too-many-files} o en
     * {@code too-large} antes de cargarlo. Lo que no sabe leer lo deja a commons-compress.
     */
    private static void scanCentralDirectory(Path zip, int maxEntries) throws PackageFailure {
        try (FileChannel ch = FileChannel.open(zip, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size < EOCD_SIZE) throw new PackageFailure(Reason.NOT_ZIP, "demasiado pequeño");
            int tailLength = (int) Math.min(size, EOCD_SIZE + 0xFFFF);
            ByteBuffer tail = read(ch, size - tailLength, tailLength);
            int eocd = -1;
            for (int i = tailLength - EOCD_SIZE; i >= 0; i--) {
                if (tail.getInt(i) == EOCD_SIG) {
                    eocd = i;
                    break;
                }
            }
            if (eocd < 0) throw new PackageFailure(Reason.NOT_ZIP, "sin fin de directorio central");
            long eocdOffset = size - tailLength + eocd;
            long cdOffset = Integer.toUnsignedLong(tail.getInt(eocd + 16));
            if (eocdOffset >= ZIP64_LOCATOR_SIZE) {
                ByteBuffer locator = read(ch, eocdOffset - ZIP64_LOCATOR_SIZE, ZIP64_LOCATOR_SIZE);
                if (locator.getInt(0) == ZIP64_LOCATOR_SIG) {
                    long zip64Eocd = locator.getLong(8);
                    if (zip64Eocd < 0 || zip64Eocd > size - 56) return;
                    ByteBuffer record = read(ch, zip64Eocd, 56);
                    if (record.getInt(0) != ZIP64_EOCD_SIG) return;
                    cdOffset = record.getLong(48);
                }
            }
            if (cdOffset < 0 || cdOffset >= size) return;
            long pos = cdOffset;
            int count = 0;
            ByteBuffer header = ByteBuffer.allocate(CFH_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            while (pos + CFH_SIZE <= size) {
                header.clear();
                if (readFully(ch, header, pos) < CFH_SIZE || header.getInt(0) != CFH_SIG) break;
                if (++count > maxEntries) throw new PackageFailure(Reason.TOO_MANY_FILES, "más de " + maxEntries + " entradas");
                int nameLength = Short.toUnsignedInt(header.getShort(28));
                int extraLength = Short.toUnsignedInt(header.getShort(30));
                int commentLength = Short.toUnsignedInt(header.getShort(32));
                pos += CFH_SIZE + nameLength + extraLength + commentLength;
                if (pos - cdOffset > MAX_CENTRAL_DIRECTORY_BYTES) {
                    throw new PackageFailure(Reason.TOO_LARGE, "directorio central de más de " + MAX_CENTRAL_DIRECTORY_BYTES + " bytes");
                }
            }
        } catch (IOException e) {
            throw new PackageFailure(Reason.NOT_ZIP, e.getMessage(), e);
        }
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
