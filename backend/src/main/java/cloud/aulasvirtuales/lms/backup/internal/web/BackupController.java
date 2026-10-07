package cloud.aulasvirtuales.lms.backup.internal.web;

import cloud.aulasvirtuales.lms.backup.internal.BackupPolicyService;
import cloud.aulasvirtuales.lms.backup.internal.BackupService;
import cloud.aulasvirtuales.lms.backup.internal.domain.BackupJob;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.web.PageRequests;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Respaldos nativos de la institución: crear, descargar, importar un paquete externo y restaurar. */
@RestController
@RequestMapping("/api/tenant/backups")
@PreAuthorize("@perm.has('backup:manage')")
public class BackupController {

    public record JobDto(UUID id, BackupJob.Kind kind, BackupJob.Trigger trigger, BackupJob.Status status, boolean includeFiles,
                         String filename, Long sizeBytes, String sha256, UUID sourceJobId, String schemaVersion,
                         Map<String, Object> stats, String error, UUID createdBy, Instant createdAt, Instant startedAt,
                         Instant finishedAt) {
        static JobDto of(BackupJob j) {
            return new JobDto(j.getId(), j.getKind(), j.getTrigger(), j.getStatus(), j.isIncludeFiles(), j.getFilename(), j.getSizeBytes(),
                    j.getSha256(), j.getSourceJobId(), j.getSchemaVersion(), j.getStats(), j.getError(), j.getCreatedBy(), j.getCreatedAt(),
                    j.getStartedAt(), j.getFinishedAt());
        }
    }
    public record CreateBackup(Boolean includeFiles) { }
    public record ImportRequest(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename, @Min(1) long sizeBytes) { }
    public record RestoreRequest(@NotBlank(message = "{validation.required}") String confirm, Boolean safetyBackup) { }
    public record PolicyBody(boolean enabled, @Min(1) @Max(720) int intervalHours, @Min(1) @Max(100) int keepLast, boolean includeFiles) { }

    private final BackupService backups;
    private final BackupPolicyService policies;
    private final TenantLookup tenants;

    public BackupController(BackupService backups, BackupPolicyService policies, TenantLookup tenants) {
        this.backups = backups;
        this.policies = policies;
        this.tenants = tenants;
    }

    @GetMapping
    public PageResponse<JobDto> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return PageResponse.of(backups.list(PageRequests.of(page, size, Sort.unsorted())).map(JobDto::of));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobDto create(@RequestBody(required = false) CreateBackup body) {
        return JobDto.of(backups.startBackup(body != null && Boolean.TRUE.equals(body.includeFiles()), BackupJob.Trigger.MANUAL, me()));
    }

    @GetMapping("/{id}")
    public JobDto get(@PathVariable UUID id) { return JobDto.of(backups.get(id)); }

    @GetMapping("/{id}/download")
    public BackupService.DownloadLink download(@PathVariable UUID id) { return backups.downloadLink(id); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) { backups.delete(id); }

    @PostMapping("/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public BackupService.UploadTicket prepareUpload(@Valid @RequestBody ImportRequest body) {
        return backups.prepareImport(body.filename(), body.sizeBytes(), me());
    }

    @PostMapping("/{id}/complete")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobDto complete(@PathVariable UUID id) { return JobDto.of(backups.completeImport(id)); }

    /** {@code confirm} debe ser el subdominio (slug) de la institución: la restauración sustituye todos sus datos. */
    @PostMapping("/{id}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobDto restore(@PathVariable UUID id, @Valid @RequestBody RestoreRequest body) {
        if (!tenants.require().slug().equals(body.confirm().trim())) throw new DomainException(ErrorCode.VALIDATION);
        return JobDto.of(backups.startRestore(id, !Boolean.FALSE.equals(body.safetyBackup()), me()));
    }

    @GetMapping("/policy")
    public BackupPolicyService.Policy policy() { return policies.get(); }

    @PutMapping("/policy")
    public BackupPolicyService.Policy putPolicy(@Valid @RequestBody PolicyBody b) {
        return policies.put(b.enabled(), b.intervalHours(), b.keepLast(), b.includeFiles());
    }

    private static UUID me() { return AuthenticatedPrincipal.current().userId(); }
}
