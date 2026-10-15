package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.text.NumberFormat;
import java.util.UUID;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

/**
 * Subida de la portada de un evento: ticket PUBLIC de propósito {@code EVENT_COVER} y cierre de la subida. Los tipos y el tope (los
 * de SITE_IMAGE) los impone el módulo de almacenamiento (422 {@code ASSET_INVALID}). Con curso, quien edita ese curso; sin curso,
 * {@code event:manage}. La portada cuenta en la cuota de archivos de la institución (comprobación temprana al pedir el ticket).
 * Sin transacción propia: {@code Assets#complete} hace el HEAD a S3 fuera de ella.
 */
@Service
public class EventUploadService {

    private final EventAccess access;
    private final Assets assets;
    private final Materials materials;

    EventUploadService(EventAccess access, Assets assets, Materials materials) {
        this.access = access;
        this.assets = assets;
        this.materials = materials;
    }

    public UploadTicket requestUpload(UUID courseId, String filename, String contentType, long sizeBytes) {
        if (courseId == null) access.requireCreateInInstitution(); else access.requireCreateInCourse(courseId);
        QuotaView q = materials.quota();
        // Sin sumar (uso + tamaño podría desbordar long): uso ≥ 0 y límite ≥ 0, así que la resta no desborda.
        if (sizeBytes > q.fileBytesLimit() - q.fileBytesUsed()) {
            long available = Math.max(0, q.fileBytesLimit() - q.fileBytesUsed());
            throw new DomainException(ErrorCode.QUOTA_EXCEEDED, NumberFormat.getIntegerInstance(LocaleContextHolder.getLocale()).format(available))
                    .withProperty("availableBytes", available).withProperty("limitBytes", q.fileBytesLimit());
        }
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PUBLIC,
                AssetPurpose.EVENT_COVER), access.currentUser());
    }

    /** Solo el dueño de un asset {@code EVENT_COVER}; cualquier otro caso es 404 (no revela existencia). */
    public AssetView complete(UUID assetId) {
        AssetView found = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!AssetPurpose.EVENT_COVER.name().equals(found.purpose()) || !access.currentUser().equals(found.ownerUserId())) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        return assets.complete(assetId);
    }
}
