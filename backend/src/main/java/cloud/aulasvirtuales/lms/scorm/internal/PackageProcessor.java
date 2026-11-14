package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.Manifest;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ManifestParser;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ZipInspector;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ZipItem;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ZipLimits;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ZipReport;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.UUID;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Procesa un paquete en {@code PROCESSING} (spec §7), en el hilo del trabajo de fondo y con la institución en el contexto:
 *
 * <ol>
 *   <li>copia el {@code .zip} conservado ({@link Assets#open}) a un temporal en {@code app.scorm.work-dir}; si el objeto no está (un
 *       respaldo restaurado sin archivos) el paquete queda {@code UNAVAILABLE};</li>
 *   <li>valida el directorio central ({@link ZipInspector}) y lee el manifiesto ({@link ManifestParser});</li>
 *   <li>cuota: si lo descomprimido declarado no cabe en lo que queda de la cuota de archivos → {@code quota};</li>
 *   <li>reserva lo declarado ({@code markExtracting}), borra los restos de un intento anterior y escribe cada archivo en flujo en
 *       {@code t/<tenant>/scorm/<id>/<ruta>} (sin la carpeta raíz), contando los bytes reales: una entrada que da más de lo que declara →
 *       {@code too-large}, y el total real tampoco pasa de 2 GiB ({@code too-large}) ni de lo que quedaba de cuota ({@code quota});</li>
 *   <li>{@code markReady} con los bytes reales.</li>
 * </ol>
 *
 * Un {@link PackageFailure}, o un fallo del almacén ({@code storage}), marca {@code FAILED} y borra lo escrito. El temporal se borra
 * siempre; el {@code .zip} se conserva. Mientras escribe renueva su concesión, para que otra réplica no lo procese a la vez. Nunca lanza:
 * lo que no se puede guardar se registra y el paquete vuelve a reclamarse cuando vence su concesión.
 */
@Component
public class PackageProcessor {

    private static final Logger log = LoggerFactory.getLogger(PackageProcessor.class);

    /** Cada cuánto, mientras escribe, renueva la concesión del paquete (muy por debajo de {@link ScormJobs#LEASE}). */
    static final java.time.Duration CLAIM_RENEWAL = java.time.Duration.ofMinutes(1);

    private final PackageStore store;
    private final PackageFiles files;
    private final ObjectStorage storage;
    private final Assets assets;
    private final Materials materials;
    private final ScormProperties props;

    PackageProcessor(PackageStore store, PackageFiles files, ObjectStorage storage, Assets assets, Materials materials, ScormProperties props) {
        this.store = store;
        this.files = files;
        this.storage = storage;
        this.assets = assets;
        this.materials = materials;
        this.props = props;
    }

    public void process(UUID packageId) {
        PackageRow row = store.find(packageId).filter(p -> "PROCESSING".equals(p.status())).orElse(null);
        if (row == null) return;
        String prefix = PackageFiles.prefix(TenantContext.require(), packageId);
        if (row.assetId() == null) {
            store.markUnavailable(packageId);
            return;
        }
        Path tmp = null;
        try {
            Files.createDirectories(props.workDir());
            tmp = Files.createTempFile(props.workDir(), "scorm-" + packageId + "-", ".zip");
            if (!download(row.assetId(), tmp)) {
                log.warn("Paquete SCORM {}: el .zip {} no está en el almacén; queda no disponible", packageId, row.assetId());
                if (store.markUnavailable(packageId)) deleteFilesQuietly(prefix);   // restos de antes de restaurar, si los hay
                return;
            }
            extract(row, tmp, prefix);
        } catch (PackageFailure f) {
            log.info("Paquete SCORM {} rechazado: {}", packageId, f.getMessage());
            fail(packageId, prefix, f.reason());
        } catch (IOException | RuntimeException e) {
            log.warn("Paquete SCORM {}: fallo del almacén o del disco: {}", packageId, e.toString());
            fail(packageId, prefix, Reason.STORAGE);
        } finally {
            deleteQuietly(tmp);
        }
    }

    /** Copia el {@code .zip} al temporal; {@code false} si el asset o su objeto ya no están. */
    private boolean download(UUID assetId, Path target) throws IOException {
        try (InputStream in = assets.open(assetId)) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (ObjectStorage.MissingObjectException e) {
            return false;
        } catch (DomainException e) {
            if (e.code() == ErrorCode.NOT_FOUND) return false;   // asset que no está READY o sin objeto
            throw e;
        }
    }

    private void extract(PackageRow row, Path tmp, String prefix) throws PackageFailure {
        UUID id = row.id();
        ZipReport report = ZipInspector.inspect(tmp, ZipLimits.DEFAULT);
        try (ZipFile zip = ZipInspector.open(tmp)) {
            Manifest manifest;
            try (InputStream in = zip.getInputStream(entry(zip, report.manifest()))) {
                manifest = ManifestParser.parse(in, report.paths());
            } catch (IOException e) {
                throw new PackageFailure(Reason.NOT_ZIP, "no se puede leer el manifiesto: " + e.getMessage(), e);
            }

            // cuota: lo que ya reservaba este paquete (un intento anterior que murió a mitad) no cuenta contra sí mismo
            QuotaView quota = materials.quota();
            long used = Math.max(0, quota.fileBytesUsed() - row.unzippedBytes());
            long remaining = Math.max(0, quota.fileBytesLimit() - used);
            long declared = report.declaredUnzippedBytes();
            if (declared > remaining) throw new PackageFailure(Reason.QUOTA, declared + " bytes y quedan " + remaining);

            store.markExtracting(id, declared);
            files.deleteAll(prefix);   // restos de un intento anterior bajo el mismo prefijo
            Budget budget = new Budget(ZipLimits.DEFAULT.maxUnzippedBytes(), remaining);
            Instant renewed = Instant.now();
            for (ZipItem item : report.files()) {
                write(zip, item, prefix, budget);
                if (Instant.now().isAfter(renewed.plus(CLAIM_RENEWAL))) {
                    renewed = Instant.now();
                    store.renewClaim(id, renewed);
                }
            }

            if (!store.markReady(id, manifest, budget.total, report.files().size(), Instant.now())) {
                // ya no está en proceso: si se borró (con su ítem), sus archivos sobran; si no, no se tocan (son de quien lo terminó)
                if (store.find(id).isEmpty()) deleteFilesQuietly(prefix);
                log.info("Paquete SCORM {} ya no estaba en proceso al terminar", id);
                return;
            }
            log.info("Paquete SCORM {} listo: {} archivos, {} bytes", id, report.files().size(), budget.total);
        } catch (IOException e) {
            throw new PackageFailure(Reason.NOT_ZIP, e.getMessage(), e);
        }
    }

    /** Una entrada al almacén en flujo, con el tamaño declarado y contando los bytes reales. */
    private void write(ZipFile zip, ZipItem item, String prefix, Budget budget) throws PackageFailure {
        InputStream raw;
        try {
            raw = zip.getInputStream(entry(zip, item));
        } catch (IOException e) {
            throw new PackageFailure(Reason.NOT_ZIP, "entrada ilegible: " + e.getMessage(), e);
        }
        try (CountingEntryStream in = new CountingEntryStream(raw, item.size(), budget)) {
            storage.putStream(PackageFiles.key(prefix, item.path()), ScormMime.typeOf(item.path()), in, item.size());
            in.requireEnd();
        } catch (IOException | RuntimeException e) {
            ExtractionStop stop = stopIn(e);
            if (stop != null) throw new PackageFailure(stop.reason, stop.getMessage() + ": " + item.path(), e);
            throw e instanceof RuntimeException r ? r : new java.io.UncheckedIOException((IOException) e);
        }
    }

    private static ZipArchiveEntry entry(ZipFile zip, ZipItem item) throws PackageFailure {
        ZipArchiveEntry e = zip.getEntry(item.zipName());
        if (e == null) throw new PackageFailure(Reason.NOT_ZIP, "entrada no encontrada al extraer");
        return e;
    }

    /**
     * Marca el fallo y borra lo escrito. Si el paquete ya no estaba en proceso (otra réplica lo terminó) sus archivos no se tocan, salvo
     * que el paquete ya no exista. Si no se puede marcar, los restos los borra el siguiente intento al vencer la concesión.
     */
    private void fail(UUID packageId, String prefix, Reason reason) {
        boolean marked;
        try {
            marked = store.markFailed(packageId, reason);
        } catch (RuntimeException e) {
            log.error("Paquete SCORM {}: no se pudo marcar como fallido ({}); se reintentará al vencer la concesión", packageId, e.toString());
            return;
        }
        if (marked || store.find(packageId).isEmpty()) deleteFilesQuietly(prefix);
    }

    private void deleteFilesQuietly(String prefix) {
        try {
            files.deleteAll(prefix);
        } catch (RuntimeException e) {
            log.warn("No se pudieron borrar los archivos de {}: {}", prefix, e.toString());
        }
    }

    private static void deleteQuietly(Path tmp) {
        if (tmp == null) return;
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException e) {
            log.warn("No se pudo borrar el temporal {}: {}", tmp, e.toString());
        }
    }

    /** La causa que detuvo la extracción, si la hay en la cadena (el almacén envuelve las excepciones del flujo). */
    private static ExtractionStop stopIn(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ExtractionStop s) return s;
            for (Throwable s : t.getSuppressed()) if (s instanceof ExtractionStop stop) return stop;
            if (t.getCause() == t) break;
        }
        return null;
    }

    // ------------------------------------------------------------------ conteo de bytes reales

    /** Bytes reales ya escritos del paquete y sus dos topes: 2 GiB ({@code too-large}) y lo que quedaba de cuota ({@code quota}). */
    static final class Budget {
        final long maxBytes;
        final long quotaBytes;
        long total;

        Budget(long maxBytes, long quotaBytes) {
            this.maxBytes = maxBytes;
            this.quotaBytes = quotaBytes;
        }

        void add(long n) throws ExtractionStop {
            total += n;
            if (total > maxBytes) throw new ExtractionStop(Reason.TOO_LARGE, "más de " + maxBytes + " bytes descomprimidos");
            if (total > quotaBytes) throw new ExtractionStop(Reason.QUOTA, "lo descomprimido no cabe en la cuota");
        }
    }

    /** Detiene la extracción con un motivo; viaja como {@link IOException} a través del almacén. */
    static final class ExtractionStop extends IOException {
        final Reason reason;

        ExtractionStop(Reason reason, String message) {
            super(message);
            this.reason = reason;
        }
    }

    /**
     * Flujo de una entrada: corta en cuanto da más bytes de los que declara el directorio central ({@code too-large}) o de lo que admite
     * el presupuesto, y trata como {@code .zip} roto ({@code not-zip}) un fallo de lectura o una entrada más corta de lo declarado.
     */
    static final class CountingEntryStream extends FilterInputStream {
        private final long declared;
        private final Budget budget;
        private long count;

        CountingEntryStream(InputStream in, long declared, Budget budget) {
            super(in);
            this.declared = declared;
            this.budget = budget;
        }

        @Override
        public int read() throws IOException {
            int b = underlying(() -> in.read());
            if (b < 0) {
                checkComplete();
                return b;
            }
            counted(1);
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            int n = underlying(() -> in.read(buf, off, len));
            if (n < 0) {
                checkComplete();
                return n;
            }
            counted(n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            throw new IOException("skip not supported");
        }

        @Override
        public boolean markSupported() { return false; }

        /** Tras escribir: lo leído es exactamente lo declarado y no queda nada más en la entrada. */
        void requireEnd() throws IOException {
            if (count < declared) throw new ExtractionStop(Reason.NOT_ZIP, "entrada más corta de lo declarado");
            int extra = underlying(() -> in.read());
            if (extra >= 0) throw new ExtractionStop(Reason.TOO_LARGE, "entrada más grande de lo declarado");
        }

        private void counted(int n) throws ExtractionStop {
            if (n <= 0) return;
            count += n;
            if (count > declared) throw new ExtractionStop(Reason.TOO_LARGE, "entrada más grande de lo declarado");
            budget.add(n);
        }

        private void checkComplete() throws ExtractionStop {
            if (count < declared) throw new ExtractionStop(Reason.NOT_ZIP, "entrada más corta de lo declarado");
        }

        private interface Read { int get() throws IOException; }

        private static int underlying(Read read) throws IOException {
            try {
                return read.get();
            } catch (ExtractionStop e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                throw (ExtractionStop) new ExtractionStop(Reason.NOT_ZIP, "datos comprimidos ilegibles: " + e.getMessage()).initCause(e);
            }
        }
    }
}
