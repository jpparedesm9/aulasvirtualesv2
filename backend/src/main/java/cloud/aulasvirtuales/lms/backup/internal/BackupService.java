package cloud.aulasvirtuales.lms.backup.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.backup.internal.domain.BackupJob;
import cloud.aulasvirtuales.lms.backup.internal.repo.BackupJobRepository;
import cloud.aulasvirtuales.lms.shared.backup.TenantRestored;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: BackupService
 *
 * Orquesta los trabajos de respaldo/restauración: registra el trabajo, lo ejecuta (en segundo plano salvo
 * {@code app.backup.async=false}), guarda el paquete en S3 y deja constancia del resultado. Los métodos públicos no abren
 * transacción larga: cada cambio de estado usa una transacción corta propia, de modo que una restauración fallida (que se
 * revierte entera) no borra su propio registro.
 */
@Service
public class BackupService implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final Duration DOWNLOAD_TTL = Duration.ofMinutes(10);
    private static final Duration UPLOAD_TTL = Duration.ofHours(1);

    public record DownloadLink(String url, Instant expiresAt, String filename) { }
    public record UploadTicket(UUID jobId, String uploadUrl, Map<String, String> headers, Instant expiresAt) { }

    private final BackupJobRepository jobs;
    private final BackupEngine engine;
    private final ObjectStorage storage;
    private final TenantLookup tenants;
    private final Permissions permissions;
    private final BackupProperties props;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final BackupNotifier notifier;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public BackupService(BackupJobRepository jobs, BackupEngine engine, ObjectStorage storage, TenantLookup tenants,
                         Permissions permissions, BackupProperties props, PlatformTransactionManager txManager,
                         ApplicationEventPublisher events, BackupNotifier notifier) {
        this.jobs = jobs;
        this.events = events;
        this.notifier = notifier;
        this.engine = engine;
        this.storage = storage;
        this.tenants = tenants;
        this.permissions = permissions;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ================================================================== API

    public Page<BackupJob> list(Pageable pageable) {
        return tx.execute(s -> jobs.findAllByOrderByCreatedAtDesc(pageable));
    }

    public BackupJob get(UUID id) {
        return tx.execute(s -> jobs.findById(id)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Function: startBackup
     *
     * Registra un respaldo y lo lanza (en segundo plano salvo {@code app.backup.async=false}). El registro puede fallar con
     * BACKUP_BUSY si ya hay un trabajo activo de la institución. Un respaldo manual falla si los archivos superan el tope; el
     * programado, en cambio, se guarda solo con los datos, lo deja anotado en las estadísticas ({@code filesSkipped}) y avisa una
     * sola vez (no repite el aviso mientras el anterior ya cayó a solo datos).
     *
     * Parameters:
     *
     *    includeFiles - Si incluye el contenido de los archivos.
     *    trigger      - Origen del respaldo (manual o programado).
     *    createdBy    - Usuario que lo pide.
     */
    public BackupJob startBackup(boolean includeFiles, BackupJob.Trigger trigger, UUID createdBy) {
        BackupJob job = register(new BackupJob(BackupJob.Kind.BACKUP, trigger, BackupJob.Status.PENDING, includeFiles, createdBy));
        dispatch(job.getId());
        return get(job.getId());
    }

    /**
     * Function: startRestore
     *
     * Restaura el respaldo indicado sobre la institución actual (tras un respaldo de seguridad si {@code safetyBackup}). El
     * respaldo de seguridad previo se guarda solo con datos (sin archivos), con origen PRE_RESTORE. Al terminar invalida las cachés
     * de permisos y publica {@code TenantRestored}.
     *
     * Throws:
     *
     *    DomainException CONFLICT si el origen no está COMPLETED, no tiene paquete guardado o es una restauración.
     */
    public BackupJob startRestore(UUID sourceJobId, boolean safetyBackup, UUID createdBy) {
        BackupJob source = get(sourceJobId);
        if (source.getStatus() != BackupJob.Status.COMPLETED || source.getStorageKey() == null
                || source.getKind() == BackupJob.Kind.RESTORE) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        BackupJob job = new BackupJob(BackupJob.Kind.RESTORE, BackupJob.Trigger.MANUAL, BackupJob.Status.PENDING, safetyBackup, createdBy);
        job.setSourceJobId(sourceJobId);
        register(job);
        dispatch(job.getId());
        return get(job.getId());
    }

    /**
     * Function: prepareImport
     *
     * Prepara la subida de un paquete creado en otra instalación (se sube directo a S3 con una URL prefirmada de 1 h).
     *
     * Throws:
     *
     *    DomainException BACKUP_INVALID si el tamaño no es positivo o supera {@code app.backup.max-archive-bytes}.
     */
    public UploadTicket prepareImport(String filename, long sizeBytes, UUID createdBy) {
        if (sizeBytes <= 0 || sizeBytes > props.maxArchiveBytes()) throw new DomainException(ErrorCode.BACKUP_INVALID, "size");
        BackupJob job = new BackupJob(BackupJob.Kind.IMPORT, BackupJob.Trigger.MANUAL, BackupJob.Status.AWAITING_UPLOAD, false, createdBy);
        String safeName = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        job.setStorage(storageKey(job.getId()), safeName);
        register(job);
        String url = storage.presignPut(job.getStorageKey(), "application/zip", sizeBytes, UPLOAD_TTL);
        return new UploadTicket(job.getId(), url, storage.putHeaders("application/zip"), Instant.now().plus(UPLOAD_TTL));
    }

    /**
     * Function: completeImport
     *
     * El cliente avisa de que terminó de subir: se valida el paquete (manifest, versión) antes de poder restaurarlo.
     *
     * Throws:
     *
     *    DomainException CONFLICT si no es una importación pendiente de subida; BACKUP_INVALID si el objeto aún no está en el
     *    almacén.
     */
    public BackupJob completeImport(UUID id) {
        BackupJob job = get(id);
        if (job.getKind() != BackupJob.Kind.IMPORT || job.getStatus() != BackupJob.Status.AWAITING_UPLOAD) throw new DomainException(ErrorCode.CONFLICT);
        if (storage.head(job.getStorageKey()).isEmpty()) throw new DomainException(ErrorCode.BACKUP_INVALID, "object not uploaded");
        tx.executeWithoutResult(s -> jobs.findById(id).orElseThrow().setStatus(BackupJob.Status.PENDING));
        dispatch(id);
        return get(id);
    }

    /**
     * Function: downloadLink
     *
     * URL prefirmada (10 min) para descargar un paquete COMPLETED; no aplica a las restauraciones (CONFLICT).
     */
    public DownloadLink downloadLink(UUID id) {
        BackupJob job = get(id);
        if (job.getStatus() != BackupJob.Status.COMPLETED || job.getStorageKey() == null || job.getKind() == BackupJob.Kind.RESTORE) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        String name = job.getFilename() != null ? job.getFilename() : "backup-" + id + ".zip";
        return new DownloadLink(storage.presignGet(job.getStorageKey(), DOWNLOAD_TTL), Instant.now().plus(DOWNLOAD_TTL), name);
    }

    /**
     * Function: delete
     *
     * Borra el trabajo y, si no es una restauración, su paquete en S3 (un fallo al borrar el objeto solo se registra).
     *
     * Throws:
     *
     *    DomainException BACKUP_BUSY si está RUNNING o PENDING.
     */
    public void delete(UUID id) {
        BackupJob job = get(id);
        if (job.getStatus() == BackupJob.Status.RUNNING || job.getStatus() == BackupJob.Status.PENDING) throw new DomainException(ErrorCode.BACKUP_BUSY);
        if (job.getStorageKey() != null && job.getKind() != BackupJob.Kind.RESTORE) {
            try {
                storage.delete(job.getStorageKey());
            } catch (RuntimeException e) {
                log.warn("No se pudo borrar el objeto {} del respaldo {}: {}", job.getStorageKey(), id, e.getClass().getSimpleName());
            }
        }
        tx.executeWithoutResult(s -> jobs.deleteById(id));
    }

    /**
     * Function: prune
     *
     * Conserva los {@code keep} respaldos programados más recientes y borra el resto (con su objeto en S3).
     */
    public void prune(int keep) {
        List<BackupJob> scheduled = tx.execute(s -> jobs.findByKindAndTriggerAndStatusOrderByCreatedAtDesc(
                BackupJob.Kind.BACKUP, BackupJob.Trigger.SCHEDULED, BackupJob.Status.COMPLETED));
        for (int i = Math.max(0, keep); scheduled != null && i < scheduled.size(); i++) delete(scheduled.get(i).getId());
    }

    /**
     * Function: failStale
     *
     * Marca como fallidos los trabajos «en curso» que llevan demasiado tiempo (el proceso que los ejecutaba murió).
     *
     * Returns:
     *
     *    Cuántos trabajos se marcaron.
     */
    public int failStale() {
        return tx.execute(s -> {
            List<BackupJob> stale = jobs.findByStatusAndStartedAtBefore(BackupJob.Status.RUNNING, Instant.now().minus(props.staleAfter()));
            stale.forEach(j -> j.markFailed("interrupted"));
            return stale.size();
        });
    }

    // ================================================================== ejecución

    private BackupJob register(BackupJob job) {
        try {
            return tx.execute(s -> jobs.saveAndFlush(job));
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BACKUP_BUSY);
        }
    }

    private void dispatch(UUID jobId) {
        UUID tenantId = TenantContext.require();
        if (props.async()) executor.submit(() -> run(tenantId, jobId));
        else run(tenantId, jobId);
    }

    /**
     * Function: run
     *
     * Ejecuta un trabajo bajo el contexto de su institución. Primero lo reclama (PENDING pasa a RUNNING en una transacción corta;
     * si ya no estaba PENDING no hace nada), trabaja en un directorio temporal que siempre borra y, ante cualquier fallo, lo marca
     * como fallido con el código del error.
     */
    void run(UUID tenantId, UUID jobId) {
        TenantContext.runAs(tenantId, () -> {
            Boolean claimed = tx.execute(s -> jobs.findById(jobId).filter(j -> j.getStatus() == BackupJob.Status.PENDING).map(j -> {
                j.markStarted();
                return true;
            }).orElse(false));
            if (!Boolean.TRUE.equals(claimed)) return;
            Path dir = null;
            try {
                dir = Files.createTempDirectory(engine.workRoot(), "aulas-job-");
                BackupJob job = get(jobId);
                switch (job.getKind()) {
                    case BACKUP -> doBackup(job, dir);
                    case RESTORE -> doRestore(job, dir);
                    case IMPORT -> doVerify(job, dir);
                }
            } catch (Throwable e) {
                log.error("Trabajo de respaldo {} fallido", jobId, e);
                String message = e instanceof DomainException d ? d.code().slug() + (d.args().length > 0 ? ": " + d.args()[0] : "")
                        : e.getClass().getSimpleName();
                tx.executeWithoutResult(s -> jobs.findById(jobId).ifPresent(j -> j.markFailed(message)));
            } finally {
                deleteQuietly(dir);
            }
        });
    }

    private void doBackup(BackupJob job, Path dir) throws IOException {
        TenantInfo tenant = tenants.require();
        Path zip = dir.resolve("backup.zip");
        BackupEngine.Manifest m;
        BackupEngine.FilesTooLargeException skipped = null;
        try {
            m = engine.create(zip, job.isIncludeFiles());
        } catch (BackupEngine.FilesTooLargeException e) {
            // El manual falla (quien lo pidió ve el motivo al momento); el programado no puede dejar a la institución sin respaldo:
            // se descarta el paquete a medias y se guarda solo con los datos, dejando constancia y avisando a quien gestiona respaldos.
            if (job.getTrigger() != BackupJob.Trigger.SCHEDULED) throw e;
            log.warn("Respaldo programado {} sin archivos: ocupan {} bytes y el tope es {}", job.getId(), e.totalBytes(), e.limitBytes());
            skipped = e;
            Files.deleteIfExists(zip);
            m = engine.create(zip, false);
        }
        String sha = BackupEngine.sha256Of(zip);
        String key = storageKey(job.getId());
        String filename = "backup-" + tenant.slug() + "-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneOffset.UTC).format(Instant.now()) + ".zip";
        storage.upload(key, "application/zip", zip);
        long size = Files.size(zip);
        Map<String, Object> stats = statsOf(m);
        if (skipped != null) {
            stats.put("filesSkipped", Map.of("reason", "too-large", "totalBytes", skipped.totalBytes(), "limitBytes", skipped.limitBytes()));
        }
        boolean filesExcluded = skipped != null;
        String schemaVersion = m.schemaVersion();
        tx.executeWithoutResult(s -> {
            BackupJob j = jobs.findById(job.getId()).orElseThrow();
            j.setStorage(key, filename);
            j.markCompleted(size, sha, schemaVersion, stats);
            if (filesExcluded) j.markFilesExcluded();
        });
        if (skipped != null && !previousScheduledSkippedFiles(job.getId())) notifier.filesSkipped(skipped.totalBytes(), skipped.limitBytes());
    }

    /**
     * Function: previousScheduledSkippedFiles
     *
     * Se avisa solo al empezar a quedarse sin archivos, no en cada ejecución (con un intervalo de 1 h serían 24 correos al día):
     * si el respaldo programado anterior ya cayó a «solo datos», ya se avisó.
     */
    private boolean previousScheduledSkippedFiles(UUID current) {
        List<BackupJob> done = tx.execute(s -> jobs.findByKindAndTriggerAndStatusOrderByCreatedAtDesc(
                BackupJob.Kind.BACKUP, BackupJob.Trigger.SCHEDULED, BackupJob.Status.COMPLETED));
        return done != null && done.stream().filter(j -> !j.getId().equals(current)).findFirst()
                .map(j -> j.getStats() != null && j.getStats().containsKey("filesSkipped")).orElse(false);
    }

    private void doRestore(BackupJob job, Path dir) throws IOException {
        BackupJob source = get(job.getSourceJobId());
        if (job.isIncludeFiles()) {                       // en un RESTORE, includeFiles significa «con respaldo de seguridad previo»
            Path safetyZip = dir.resolve("safety.zip");
            BackupEngine.Manifest sm = engine.create(safetyZip, false);
            BackupJob safety = new BackupJob(BackupJob.Kind.BACKUP, BackupJob.Trigger.PRE_RESTORE, BackupJob.Status.COMPLETED, false, job.getCreatedBy());
            String key = storageKey(safety.getId());
            storage.upload(key, "application/zip", safetyZip);
            safety.setStorage(key, "pre-restore-" + safety.getId() + ".zip");
            safety.markCompleted(Files.size(safetyZip), BackupEngine.sha256Of(safetyZip), sm.schemaVersion(), statsOf(sm));
            tx.executeWithoutResult(s -> jobs.saveAndFlush(safety));
            Files.delete(safetyZip);
        }
        Path zip = dir.resolve("restore.zip");
        storage.download(source.getStorageKey(), zip);
        BackupEngine.Report report = engine.restore(zip);
        permissions.invalidateCaches();
        events.publishEvent(new TenantRestored(TenantContext.require(), Instant.now()));   // tablas y archivos ya escritos
        Map<String, Object> stats = new LinkedHashMap<>(report.stats());
        if (!report.warnings().isEmpty()) stats.put("warnings", report.warnings());
        tx.executeWithoutResult(s -> jobs.findById(job.getId()).orElseThrow().markCompleted(null, null, null, stats));
    }

    private void doVerify(BackupJob job, Path dir) throws IOException {
        Path zip = dir.resolve("import.zip");
        storage.download(job.getStorageKey(), zip);
        long size = Files.size(zip);
        if (size > props.maxArchiveBytes()) throw new DomainException(ErrorCode.BACKUP_INVALID, "size");
        BackupEngine.Manifest m = engine.readManifest(zip);
        String sha = BackupEngine.sha256Of(zip);
        tx.executeWithoutResult(s -> jobs.findById(job.getId()).orElseThrow().markCompleted(size, sha, m.schemaVersion(), statsOf(m)));
    }

    private static Map<String, Object> statsOf(BackupEngine.Manifest m) {
        Map<String, Object> stats = new LinkedHashMap<>();
        m.tables().forEach(t -> stats.put(t.name(), t.rows()));
        stats.put("files", m.fileCount());
        stats.put("sourceTenant", m.tenantSlug());
        stats.put("createdAt", m.createdAt().toString());
        return stats;
    }

    private static String storageKey(UUID jobId) {
        return "t/" + TenantContext.require() + "/prv/backups/" + jobId + ".zip";
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (var files = Files.walk(dir)) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) { }
    }

    @Override
    public void destroy() { executor.shutdown(); }
}
