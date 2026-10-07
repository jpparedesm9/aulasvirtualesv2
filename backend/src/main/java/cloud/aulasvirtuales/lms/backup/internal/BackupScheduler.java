package cloud.aulasvirtuales.lms.backup.internal;

import cloud.aulasvirtuales.lms.backup.internal.domain.BackupJob;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Lanza los respaldos automáticos de cada institución cuando toca y retira los más antiguos (retención). */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class BackupScheduler {
    private static final Logger log = LoggerFactory.getLogger(BackupScheduler.class);

    private final TenantLookup tenants;
    private final BackupPolicyService policies;
    private final BackupService backups;

    BackupScheduler(TenantLookup tenants, BackupPolicyService policies, BackupService backups) {
        this.tenants = tenants;
        this.policies = policies;
        this.backups = backups;
    }

    @Scheduled(fixedDelayString = "${app.backup.scheduler-delay:PT5M}", initialDelayString = "${app.backup.scheduler-initial-delay:PT2M}")
    void run() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> {
                    backups.failStale();
                    policies.claimDue().ifPresent(due -> {
                        try {
                            backups.startBackup(due.includeFiles(), BackupJob.Trigger.SCHEDULED, null);
                            backups.prune(due.keepLast());
                        } catch (DomainException e) {
                            if (e.code() != ErrorCode.BACKUP_BUSY) throw e;
                        }
                    });
                });
            } catch (RuntimeException e) {
                log.warn("Respaldo programado fallido para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }
}
