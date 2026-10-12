package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Cuerpo de la limpieza periódica del foro: actúa sobre la institución del contexto, en una sola transacción. */
@Component
class ForumJobs {
    /** Un adjunto subido y completado que ningún mensaje usa pasado este tiempo se considera abandonado (como el material). */
    static final Duration ORPHAN_ASSET_AGE = Duration.ofHours(24);

    /** Qué se borró en una pasada. */
    record Result(int reports, int orphanAssets) { }

    private final ReportStore reports;
    private final AttachmentStore attachments;
    private final Assets assets;
    private final ForumProperties props;
    private final TransactionTemplate tx;

    ForumJobs(ReportStore reports, AttachmentStore attachments, Assets assets, ForumProperties props, PlatformTransactionManager txManager) {
        this.reports = reports;
        this.attachments = attachments;
        this.assets = assets;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Borra los reportes resueltos hace más de {@code reportRetention} (los pendientes se conservan) y los assets
     * {@code FORUM_ATTACHMENT} READY completados hace más de {@link #ORPHAN_ASSET_AGE} que ningún mensaje adjunta. Las subidas
     * PENDING abandonadas ya las barre la limpieza de material ({@code Assets.deleteStalePending} no distingue propósito).
     * Cada huérfano se borra bajo el bloqueo asesor de {@link AttachmentStore#lockAsset} y tras volver a comprobar que nadie
     * lo adjuntó mientras tanto: un mensaje que se publica a la vez no pierde su adjunto ni falla con 500.
     */
    Result cleanup() {
        Instant now = Instant.now();
        return tx.execute(st -> {
            int removedReports = reports.deleteResolvedBefore(now.minus(props.reportRetention()));
            List<UUID> candidates = assets.readyIdsCompletedBefore(AssetPurpose.FORUM_ATTACHMENT, now.minus(ORPHAN_ASSET_AGE));
            Set<UUID> attached = attachments.alreadyAttached(candidates);
            int orphans = 0;
            for (UUID id : candidates.stream().filter(c -> !attached.contains(c)).sorted().toList()) {
                // Mismo bloqueo y mismo orden que attach: un adjunto en curso termina antes y aquí se vuelve a comprobar.
                attachments.lockAsset(id);
                if (!attachments.alreadyAttached(List.of(id)).isEmpty()) continue;
                assets.delete(id);
                orphans++;
            }
            return new Result(removedReports, orphans);
        });
    }
}
