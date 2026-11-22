package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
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
 * Class: AssignmentUploadService
 *
 * Upload of a submission's files: PRIVATE ticket with purpose {@code ASSIGNMENT_SUBMISSION} and closing of the upload. The
 * types and the technical cap are imposed by the storage module (422 {@code ASSET_INVALID}); here, in addition, the assignment's cap and submission
 * type. No transaction of its own: {@code Assets#complete} does the HEAD to S3 outside of it.
 */
@Service
public class AssignmentUploadService {

    /** What the client needs to submit the already uploaded file. */
    public record Completed(UUID assetId, String filename, String contentType, long sizeBytes) { }

    private final AssignmentAccess access;
    private final AssignmentStore configs;
    private final SubmissionStore submissions;
    private final Assets assets;
    private final AssignmentClock clock;

    AssignmentUploadService(AssignmentAccess access, AssignmentStore configs, SubmissionStore submissions, Assets assets,
                            AssignmentClock clock) {
        this.access = access;
        this.configs = configs;
        this.submissions = submissions;
        this.assets = assets;
        this.clock = clock;
    }

    /** Only whoever can submit (enrolled and not editing) and only if the assignment accepts files and the size fits its cap. */
    public UploadTicket requestUpload(UUID courseId, UUID itemId, String filename, String contentType, long sizeBytes) {
        AssignmentAccess.Ctx ctx = access.requireSubmitter(courseId, itemId);
        ctx.course().requireWritable();
        Config c = configs.findByItem(itemId).filter(x -> x.courseId().equals(courseId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        AssignmentRules.Window window = AssignmentRules.window(clock.now(), c.openAt(), c.dueAt(), c.cutoffAt());
        if (window == AssignmentRules.Window.NOT_OPEN || window == AssignmentRules.Window.CLOSED) {
            throw new DomainException(ErrorCode.ASSIGNMENT_CLOSED);
        }
        if (submissions.find(itemId, ctx.userId()).filter(r -> r.gradedAt() != null).isPresent()) {
            throw new DomainException(ErrorCode.ASSIGNMENT_LOCKED);
        }
        if (!c.acceptFiles()) throw new DomainException(ErrorCode.VALIDATION);
        if (sizeBytes > c.maxFileBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, NumberFormat.getIntegerInstance(LocaleContextHolder.getLocale())
                    .format(c.maxFileBytes())).withProperty("maxBytes", c.maxFileBytes());
        }
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.ASSIGNMENT_SUBMISSION), ctx.userId());
    }

    /** Only the owner of an {@code ASSIGNMENT_SUBMISSION} asset; any other case is 404 (does not reveal existence). */
    public Completed complete(UUID courseId, UUID itemId, UUID assetId) {
        AssignmentAccess.Ctx ctx = access.requireSubmitter(courseId, itemId);
        ctx.course().requireWritable();
        AssetView found = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!AssetPurpose.ASSIGNMENT_SUBMISSION.name().equals(found.purpose()) || !ctx.userId().equals(found.ownerUserId())) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        AssetView ready = assets.complete(assetId);
        return new Completed(ready.id(), ready.originalFilename(), ready.contentType(), ready.sizeBytes());
    }
}
