package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.PackageOfAsset;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.PackageView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Subir o reemplazar el paquete de una actividad (spec §7): ticket PRIVATE de propósito {@code SCORM_PACKAGE} (solo {@code .zip}, con el
 * «máximo por archivo» de la institución y la cuota de archivos) y cierre de la subida, que da de alta el paquete {@code PROCESSING} para
 * el trabajo de fondo (nunca se procesa dentro de la petición).
 *
 * <p><b>Vigente o reemplazo.</b> Sin un vigente {@code READY}, el paquete nuevo es el vigente (un vigente {@code FAILED} sin intentos se
 * borra; uno en proceso o no disponible deja de serlo y lo barre el barrido). Con un vigente {@code READY}, el nuevo es un reemplazo que
 * pasa a vigente al quedar {@code READY}. Con un reemplazo aún en proceso: 409 {@code CONFLICT} {@code reason=processing}. Un reemplazo
 * {@code FAILED} anterior se descarta (fila, {@code .zip} y archivos).
 *
 * <p>Sin transacción propia en la petición: {@code Assets#complete} hace el HEAD a S3 fuera de ella; el alta va en su propia transacción
 * con la actividad bloqueada (la misma fila que bloquea {@code PackageStore} al marcar un paquete listo), así la decisión vigente/reemplazo
 * no compite con el trabajo de fondo.
 */
@Service
public class ScormUploadService {
    private static final Logger log = LoggerFactory.getLogger(ScormUploadService.class);

    private final ScormAccess access;
    private final ScormActivityStore activities;
    private final PackageStore packages;
    private final PackageFiles files;
    private final ScormViews views;
    private final Materials materials;
    private final Assets assets;
    private final TransactionTemplate tx;

    ScormUploadService(ScormAccess access, ScormActivityStore activities, PackageStore packages, PackageFiles files, ScormViews views,
                       Materials materials, Assets assets, PlatformTransactionManager txManager) {
        this.access = access;
        this.activities = activities;
        this.packages = packages;
        this.files = files;
        this.views = views;
        this.materials = materials;
        this.assets = assets;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Ticket de subida del {@code .zip}: {@code course:update}, curso que admite escrituras, actividad del curso (404), nombre
     * {@code .zip} (422 {@code ASSET_INVALID}; el tipo lo valida el almacenamiento), sin un reemplazo en proceso (409) y, como el material,
     * el máximo por archivo y la cuota de la institución (422 {@code UPLOAD_TOO_LARGE} / 409 {@code QUOTA_EXCEEDED}).
     */
    public UploadTicket requestUpload(UUID courseId, UUID itemId, String filename, String contentType, long sizeBytes) {
        ScormAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        requireActivity(courseId, itemId);
        if (filename == null || !filename.strip().toLowerCase(Locale.ROOT).endsWith(".zip") || filename.strip().length() <= ".zip".length()) {
            throw new DomainException(ErrorCode.ASSET_INVALID);
        }
        if (replacementInProgress(itemId)) throw processing();
        materials.checkFileUpload(sizeBytes);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.SCORM_PACKAGE), ctx.userId());
    }

    /**
     * Cierra la subida y da de alta el paquete en proceso. Solo el dueño de un asset {@code SCORM_PACKAGE}; cualquier otro caso es 404
     * (no revela existencia). Completar otra vez el mismo {@code .zip} devuelve su paquete (idempotente).
     */
    public PackageView complete(UUID courseId, UUID itemId, UUID assetId) {
        ScormAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        requireActivity(courseId, itemId);
        AssetView found = assets.find(assetId).orElseThrow(ScormInput::notFound);
        if (!AssetPurpose.SCORM_PACKAGE.name().equals(found.purpose()) || !ctx.userId().equals(found.ownerUserId())) {
            throw ScormInput.notFound();
        }
        Optional<PackageView> again = existing(itemId, assetId);
        if (again.isPresent()) return again.get();
        if (replacementInProgress(itemId)) throw processing();
        assets.complete(assetId);
        Optional<PackageView> created = tx.execute(s -> register(itemId, assetId, ctx.userId()));
        if (created == null || created.isEmpty()) {
            // Otra subida dejó un reemplazo en proceso entre la comprobación y el alta: este .zip ya no tiene dueño.
            assets.delete(assetId);
            throw processing();
        }
        return created.get();
    }

    /**
     * El alta, con la actividad bloqueada. Vacío si hay un reemplazo en proceso (quien llama responde 409). Descarta los paquetes
     * fallidos que este alta deja atrás (vigente sin intentos o reemplazo): fila y {@code .zip} ya, archivos tras el commit.
     */
    private Optional<PackageView> register(UUID itemId, UUID assetId, UUID userId) {
        activities.findForUpdate(itemId).orElseThrow(ScormInput::notFound);
        Optional<PackageView> again = existing(itemId, assetId);
        if (again.isPresent()) return again;
        Optional<PackageRow> current = packages.current(itemId);
        Optional<PackageRow> pending = packages.pendingReplacement(itemId);
        if (pending.filter(p -> "PROCESSING".equals(p.status())).isPresent()) return Optional.empty();

        boolean asCurrent = current.filter(p -> "READY".equals(p.status())).isEmpty();
        List<PackageRow> discard = new ArrayList<>();
        pending.filter(p -> "FAILED".equals(p.status())).ifPresent(discard::add);
        if (asCurrent) current.filter(p -> "FAILED".equals(p.status())).ifPresent(discard::add);
        UUID id;
        try {
            id = packages.insertProcessing(itemId, assetId, asCurrent, userId);
        } catch (IllegalStateException e) {
            throw new DomainException(ErrorCode.CONFLICT).withProperty("reason", "replaced");   // no debería pasar: la actividad está bloqueada
        }
        discard(discard);
        return Optional.of(views.packageView(packages.find(id).orElseThrow()));
    }

    /** Borra los paquetes fallidos que ya no son vigentes ni tienen intentos: fila y {@code .zip} ya; sus archivos (si quedó alguno), tras el commit. */
    private void discard(List<PackageRow> failed) {
        UUID tenant = TenantContext.require();
        List<String> prefixes = new ArrayList<>();
        for (PackageRow p : failed) {
            if (!packages.delete(p.id())) continue;   // tiene intentos o sigue vigente: lo deja para el barrido
            if (p.assetId() != null) assets.delete(p.assetId());
            prefixes.add(PackageFiles.prefix(tenant, p.id()));
        }
        if (prefixes.isEmpty()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                for (String prefix : prefixes) {
                    try {
                        files.deleteAll(prefix);
                    } catch (RuntimeException e) {
                        log.warn("No se pudieron borrar los archivos SCORM de {}: {}", prefix, e.toString());
                    }
                }
            }
        });
    }

    /** El paquete que ya tiene ese {@code .zip}: el suyo si es de esta actividad; 404 si es de otra. */
    private Optional<PackageView> existing(UUID itemId, UUID assetId) {
        Optional<PackageOfAsset> owner = activities.packageOfAsset(assetId);
        if (owner.isEmpty()) return Optional.empty();
        if (!owner.get().itemId().equals(itemId)) throw ScormInput.notFound();
        return packages.find(owner.get().packageId()).map(views::packageView);
    }

    private boolean replacementInProgress(UUID itemId) {
        return packages.pendingReplacement(itemId).filter(p -> "PROCESSING".equals(p.status())).isPresent();
    }

    private void requireActivity(UUID courseId, UUID itemId) {
        activities.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(ScormInput::notFound);
    }

    private static DomainException processing() {
        return new DomainException(ErrorCode.CONFLICT).withProperty("reason", "processing");
    }
}
