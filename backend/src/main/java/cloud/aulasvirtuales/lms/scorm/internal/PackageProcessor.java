package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.Claim;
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
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Procesa un paquete en {@code PROCESSING} (spec §7), en el hilo del trabajo de fondo y con la institución en el contexto, como dueño de
 * un reclamo ({@link Claim}):
 *
 * <ol>
 *   <li>copia el {@code .zip} conservado ({@link Assets#open}) a un temporal en {@code app.scorm.work-dir}; si el paquete no tiene
 *       {@code .zip} o su objeto no está (un respaldo restaurado sin archivos) queda {@code UNAVAILABLE};</li>
 *   <li>valida el directorio central ({@link ZipInspector}) y lee el manifiesto ({@link ManifestParser});</li>
 *   <li>cuota: si lo descomprimido declarado no cabe en lo que queda de la cuota de archivos → {@code quota};</li>
 *   <li>reserva lo declarado ({@code markExtracting}), borra los restos de un intento anterior y escribe cada archivo en flujo en
 *       {@code t/<tenant>/scorm/<id>/<ruta>} (sin la carpeta raíz), contando los bytes reales: una entrada que da más de lo que declara →
 *       {@code too-large}, y el total real tampoco pasa de 2 GiB ({@code too-large}) ni de lo que quedaba de cuota ({@code quota});</li>
 *   <li>{@code markReady} con los bytes reales.</li>
 * </ol>
 *
 * <p>Renueva la concesión tras descargar, antes de descomprimir y cada {@link #CLAIM_RENEWAL} mientras escribe; si deja de ser el dueño
 * (su ficha ya no es la vigente) para sin marcar nada; solo borra los archivos del prefijo si la fila del paquete ya no existe (se borró con
 * su ítem a mitad), porque si existe el paquete es de otra réplica.
 *
 * <p>Un {@link PackageFailure}, o un fallo del almacén ({@code storage}), marca {@code FAILED} y borra lo escrito. Cualquier otro
 * {@link Throwable} (p. ej. un {@link Error}) también lo marca {@code storage}, para que un paquete venenoso no se reclame para siempre;
 * los errores de la máquina virtual se vuelven a lanzar después. El temporal se borra siempre; el {@code .zip} se conserva.
 */
@Component
public class PackageProcessor {

    private static final Logger log = LoggerFactory.getLogger(PackageProcessor.class);

    /** Cada cuánto, mientras escribe, renueva la concesión del paquete (muy por debajo de {@link ScormJobs#LEASE}). */
    static final java.time.Duration CLAIM_RENEWAL = java.time.Duration.ofMinutes(1);
    /** Nombre de los temporales: {@code aulas-scorm-<packageId>-<azar>.zip}. */
    static final String TEMP_PREFIX = "aulas-scorm-";

    private final PackageStore store;
    private final PackageFiles files;
    private final ObjectStorage storage;
    private final Assets assets;
    private final Materials materials;
    private final ScormProperties props;
    /** Temporales en uso en esta réplica: la limpieza de temporales viejos no los toca. */
    private final Set<Path> inFlight = ConcurrentHashMap.newKeySet();

    PackageProcessor(PackageStore store, PackageFiles files, ObjectStorage storage, Assets assets, Materials materials, ScormProperties props) {
        this.store = store;
        this.files = files;
        this.storage = storage;
        this.assets = assets;
        this.materials = materials;
        this.props = props;
    }

    /** Reclama ese paquete (si está en proceso y nadie lo tiene) y lo procesa. */
    public void process(UUID packageId) {
        store.claim(packageId, Instant.now(), ScormJobs.LEASE).ifPresent(this::process);
    }

    /** Procesa el paquete del reclamo. */
    public void process(Claim claim) {
        UUID packageId = claim.packageId();
        PackageRow row = store.find(packageId).filter(p -> "PROCESSING".equals(p.status())).orElse(null);
        if (row == null) return;
        String prefix = PackageFiles.prefix(TenantContext.require(), packageId);
        Path tmp = null;
        try {
            if (row.assetId() == null) {
                if (store.markUnavailable(claim)) deleteFilesQuietly(prefix);   // sin .zip: restos de antes, si los hay
                return;
            }
            Files.createDirectories(props.workDir());
            tmp = Files.createTempFile(props.workDir(), TEMP_PREFIX + packageId + "-", ".zip");
            inFlight.add(tmp);
            if (!download(row.assetId(), tmp)) {
                log.warn("Paquete SCORM {}: el .zip {} no está en el almacén; queda no disponible", packageId, row.assetId());
                if (store.markUnavailable(claim)) deleteFilesQuietly(prefix);   // restos de antes de restaurar, si los hay
                return;
            }
            renew(claim);
            extract(claim, row, tmp, prefix);
        } catch (ClaimLost e) {
            if (packageGone(packageId)) {
                // el paquete se borró (con su ítem) a mitad: nadie más reclamará este prefijo, así que sus archivos sobran
                log.info("Paquete SCORM {} borrado mientras se procesaba; se borran sus archivos", packageId);
                deleteFilesQuietly(prefix);
            } else {
                log.warn("Paquete SCORM {}: otra réplica tomó el reclamo; se deja sin tocar", packageId);
            }
        } catch (PackageFailure f) {
            log.info("Paquete SCORM {} rechazado: {}", packageId, f.getMessage());
            fail(claim, prefix, f.reason());
        } catch (IOException | RuntimeException e) {
            log.warn("Paquete SCORM {}: fallo del almacén o del disco: {}", packageId, e.toString());
            fail(claim, prefix, Reason.STORAGE);
        } catch (Throwable t) {
            log.error("Paquete SCORM {}: error inesperado; se marca como fallido (storage)", packageId, t);
            fail(claim, prefix, Reason.STORAGE);
            if (t instanceof VirtualMachineError vm) throw vm;
        } finally {
            if (tmp != null) inFlight.remove(tmp);
            deleteQuietly(tmp);
        }
    }

    /**
     * Borra los temporales {@code aulas-scorm-*.zip} de {@code work-dir} más viejos que la concesión que no están en uso en esta réplica
     * (los deja una réplica que murió a mitad). Devuelve cuántos borró.
     */
    public int deleteStaleTempFiles(Instant now) {
        Path dir = props.workDir();
        if (!Files.isDirectory(dir)) return 0;
        Instant before = now.minus(ScormJobs.LEASE);
        int deleted = 0;
        try (DirectoryStream<Path> stale = Files.newDirectoryStream(dir, TEMP_PREFIX + "*.zip")) {
            for (Path p : stale) {
                try {
                    if (inFlight.contains(p) || !Files.isRegularFile(p) || !Files.getLastModifiedTime(p).toInstant().isBefore(before)) continue;
                    if (Files.deleteIfExists(p)) deleted++;
                } catch (IOException e) {
                    log.warn("No se pudo borrar el temporal viejo {}: {}", p, e.toString());
                }
            }
        } catch (IOException e) {
            log.warn("No se pudo recorrer {} para borrar temporales viejos: {}", dir, e.toString());
        }
        if (deleted > 0) log.info("Borrados {} temporales viejos de paquetes SCORM en {}", deleted, dir);
        return deleted;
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

    private void extract(Claim claim, PackageRow row, Path tmp, String prefix) throws PackageFailure {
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

            if (!store.markExtracting(claim, declared)) throw new ClaimLost();
            renew(claim);
            files.deleteAll(prefix);   // restos de un intento anterior bajo el mismo prefijo
            Budget budget = new Budget(ZipLimits.DEFAULT.maxUnzippedBytes(), remaining);
            Instant renewed = Instant.now();
            for (ZipItem item : report.files()) {
                write(zip, item, prefix, budget);
                if (Instant.now().isAfter(renewed.plus(CLAIM_RENEWAL))) {
                    renew(claim);
                    renewed = Instant.now();
                }
            }

            if (!store.markReady(claim, manifest, budget.total, report.files().size(), Instant.now())) {
                // ya no es el dueño: si el paquete se borró (con su ítem), sus archivos sobran; si no, son de quien lo tiene ahora
                if (store.find(claim.packageId()).isEmpty()) deleteFilesQuietly(prefix);
                log.info("Paquete SCORM {} ya no era de este reclamo al terminar", claim.packageId());
                return;
            }
            log.info("Paquete SCORM {} listo: {} archivos, {} bytes", claim.packageId(), report.files().size(), budget.total);
        } catch (IOException e) {
            throw new PackageFailure(Reason.NOT_ZIP, e.getMessage(), e);
        }
    }

    /** Renueva la concesión con la hora real; si ya no es el dueño, {@link ClaimLost}. */
    private void renew(Claim claim) {
        if (!store.renewClaim(claim, Instant.now())) throw new ClaimLost();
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
     * Marca el fallo y borra lo escrito, solo si este reclamo sigue siendo el dueño (o el paquete ya no existe): si otra réplica lo tomó,
     * sus archivos no se tocan. Si no se puede marcar, los restos los borra el siguiente reclamo al vencer la concesión.
     */
    private void fail(Claim claim, String prefix, Reason reason) {
        boolean marked;
        try {
            marked = store.markFailed(claim, reason);
        } catch (RuntimeException e) {
            log.error("Paquete SCORM {}: no se pudo marcar como fallido ({}); se reintentará al vencer la concesión", claim.packageId(),
                    e.toString());
            return;
        }
        if (marked || store.find(claim.packageId()).isEmpty()) deleteFilesQuietly(prefix);
    }

    /** ¿Ya no existe la fila del paquete? Ante la duda (la consulta falla), {@code false}: no se borra nada que pueda ser de otra réplica. */
    private boolean packageGone(UUID packageId) {
        try {
            return store.find(packageId).isEmpty();
        } catch (RuntimeException e) {
            log.warn("Paquete SCORM {}: no se pudo comprobar si sigue existiendo: {}", packageId, e.toString());
            return false;
        }
    }

    /** Este reclamo ya no es el vigente: otra réplica tiene el paquete (o el paquete ya no existe). */
    static final class ClaimLost extends RuntimeException {
        ClaimLost() { super("claim lost", null, false, false); }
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
