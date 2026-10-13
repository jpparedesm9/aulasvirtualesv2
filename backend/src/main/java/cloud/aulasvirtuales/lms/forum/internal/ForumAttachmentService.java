package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Subida de adjuntos del foro (spec §6): ticket PRIVATE de propósito {@code FORUM_ATTACHMENT} y cierre de la subida. Los tipos y
 * el tope los impone el módulo de almacenamiento (422 {@code ASSET_INVALID}). Sin transacción propia: {@code Assets#complete}
 * hace el HEAD a S3 fuera de ella y la autorización ({@link ForumAccess}) no debe mantener bloqueos mientras tanto.
 */
@Service
public class ForumAttachmentService {

    /** Lo que el cliente necesita para adjuntar el archivo ya subido. */
    public record Completed(UUID assetId, String filename, String contentType, long sizeBytes) { }

    private final ForumAccess access;
    private final Assets assets;

    public ForumAttachmentService(ForumAccess access, Assets assets) {
        this.access = access;
        this.assets = assets;
    }

    public UploadTicket requestUpload(UUID courseId, String filename, String contentType, long sizeBytes) {
        return requestUpload(SpaceRef.wall(courseId), filename, contentType, sizeBytes);
    }

    /** Exige poder escribir en el espacio pedido (los adjuntos se vinculan luego a un mensaje de ese espacio). */
    public UploadTicket requestUpload(SpaceRef space, String filename, String contentType, long sizeBytes) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        rejectInVideoSpace(ctx);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.FORUM_ATTACHMENT), ctx.userId());
    }

    /** Un espacio de vídeo no admite adjuntos (como crear o responder con ellos): 422, sin emitir ni cerrar tickets. */
    private static void rejectInVideoSpace(ForumAccess.Ctx ctx) {
        if (ctx.space().kind() == SpaceView.Kind.VIDEO) throw new DomainException(ErrorCode.VALIDATION);
    }

    /** Solo el dueño de un asset {@code FORUM_ATTACHMENT} de esta institución; cualquier otro caso es 404 (no revela existencia). */
    public Completed complete(UUID courseId, UUID assetId) {
        return complete(SpaceRef.wall(courseId), assetId);
    }

    public Completed complete(SpaceRef space, UUID assetId) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        rejectInVideoSpace(ctx);
        AssetView found = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!AssetPurpose.FORUM_ATTACHMENT.name().equals(found.purpose()) || !ctx.userId().equals(found.ownerUserId())) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        AssetView ready = assets.complete(assetId);
        return new Completed(ready.id(), ready.originalFilename(), ready.contentType(), ready.sizeBytes());
    }
}
