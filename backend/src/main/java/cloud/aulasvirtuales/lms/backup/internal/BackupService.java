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
 * Orchestrates the backup/restore jobs: registers the job, runs it (in the background unless
 * {@code app.backup.async=false}), saves the package to S3 and records the result. The public methods do not open a
 * long transaction: each state change uses its own short transaction, so that a failed restore (which is
 * rolled back entirely) does not delete its own record.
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
     * Registers a backup and launches it (in the background unless {@code app.backup.async=false}). Registration may fail with
     * BACKUP_BUSY if the institution already has an active job. A manual backup fails if the files exceed the cap; the
     * scheduled one, instead, is saved with data only, notes it in the statistics ({@code filesSkipped}) and warns
     * only once (it does not repeat the warning while the previous one had already fallen back to data only).
     *
     * Parameters:
     *
     *    includeFiles - Whether it includes the files' content.
     *    trigger      - Origin of the backup (manual or scheduled).
     *    createdBy    - User who requests it.
     */
    public BackupJob startBackup(boolean includeFiles, BackupJob.Trigger trigger, UUID createdBy) {
        BackupJob job = register(new BackupJob(BackupJob.Kind.BACKUP, trigger, BackupJob.Status.PENDING, includeFiles, createdBy));
        dispatch(job.getId());
        return get(job.getId());
    }

    /**
     * Function: startRestore
     *
     * Restores the given backup over the current institution (after a safety backup if {@code safetyBackup}). The prior
     * safety backup is saved with data only (no files), with origin PRE_RESTORE. When finished it invalidates the permission
     * caches and publishes {@code TenantRestored}.
     *
     * Throws:
     *
     *    DomainException CONFLICT if the source is not COMPLETED, has no saved package or is a restore.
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
     * Prepares the upload of a package created on another installation (it is uploaded straight to S3 with a 1 h presigned URL).
     *
     * Throws:
     *
     *    DomainException BACKUP_INVALID if the size is not positive or exceeds {@code app.backup.max-archive-bytes}.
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
     * The client reports that the upload finished: the package is validated (manifest, version) before it can be restored.
     *
     * Throws:
     *
     *    DomainException CONFLICT if it is not an import pending upload; BACKUP_INVALID if the object is not yet in the
     *    store.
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
     * Presigned URL (10 min) to download a COMPLETED package; does not apply to restores (CONFLICT).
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
     * Deletes the job and, if it is not a restore, its package in S3 (a failure deleting the object is only logged).
     *
     * Throws:
     *
     *    DomainException BACKUP_BUSY if it is RUNNING or PENDING.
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
     * Keeps the {@code keep} most recent scheduled backups and deletes the rest (with their S3 object).
     */
    public void prune(int keep) {
        List<BackupJob> scheduled = tx.execute(s -> jobs.findByKindAndTriggerAndStatusOrderByCreatedAtDesc(
                BackupJob.Kind.BACKUP, BackupJob.Trigger.SCHEDULED, BackupJob.Status.COMPLETED));
        for (int i = Math.max(0, keep); scheduled != null && i < scheduled.size(); i++) delete(scheduled.get(i).getId());
    }

    /**
     * Function: failStale
     *
     * Marks as failed the «in progress» jobs that have been running for too long (the process that was running them died).
     *
     * Returns:
     *
     *    How many jobs were marked.
     */
    public int failStale() {
        return tx.execute(s -> {
            List<BackupJob> stale = jobs.findByStatusAndStartedAtBefore(BackupJob.Status.RUNNING, Instant.now().minus(props.staleAfter()));
            stale.forEach(j -> j.markFailed("interrupted"));
            return stale.size();
        });
    }

    // ================================================================== execution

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
     * Runs a job under its institution's context. It first claims it (PENDING becomes RUNNING in a short transaction;
     * if it was no longer PENDING it does nothing), works in a temporary directory that it always deletes and, on any failure, marks it
     * as failed with the error's code.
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
            // The manual one fails (whoever requested it sees the reason right away); the scheduled one cannot leave the institution without a backup:
            // the half-written package is discarded and it is saved with data only, leaving a record and warning whoever manages backups.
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
     * A warning is sent only when it starts running without files, not on every run (with a 1 h interval it would be 24 emails a day):
     * if the previous scheduled backup had already fallen back to «data only», the warning was already sent.
     */
    private boolean previousScheduledSkippedFiles(UUID current) {
        List<BackupJob> done = tx.execute(s -> jobs.findByKindAndTriggerAndStatusOrderByCreatedAtDesc(
                BackupJob.Kind.BACKUP, BackupJob.Trigger.SCHEDULED, BackupJob.Status.COMPLETED));
        return done != null && done.stream().filter(j -> !j.getId().equals(current)).findFirst()
                .map(j -> j.getStats() != null && j.getStats().containsKey("filesSkipped")).orElse(false);
    }

    private void doRestore(BackupJob job, Path dir) throws IOException {
        BackupJob source = get(job.getSourceJobId());
        if (job.isIncludeFiles()) {                       // in a RESTORE, includeFiles means «with a prior safety backup»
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
        events.publishEvent(new TenantRestored(TenantContext.require(), Instant.now()));   // tables and files already written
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
