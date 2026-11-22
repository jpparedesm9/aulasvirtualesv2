package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.internal.grading.FieldError;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: QuestionImages
 *
 * Question images ({@code QUIZ_IMAGE}): private, like the course material (served with a 10-minute signed GET), and
 * counted in the institution's file quota. Up to {@link #MAX} per question, shown after the statement. An image that no
 * question and no attempt snapshot uses any more is deleted.
 */
@Component
public class QuestionImages {

    private static final Logger log = LoggerFactory.getLogger(QuestionImages.class);

    public static final int MAX = 5;

    /** An image of the question with its signed URL (null if the asset is no longer ready). */
    record ImageView(UUID assetId, String url) { }

    private final Assets assets;
    private final Materials materials;
    private final BankStore store;
    private final TransactionTemplate tx;

    QuestionImages(Assets assets, Materials materials, BankStore store, PlatformTransactionManager txManager) {
        this.assets = assets;
        this.materials = materials;
        this.store = store;
        this.tx = new TransactionTemplate(txManager);
    }

    /** PRIVATE ticket with purpose {@code QUIZ_IMAGE}; first, the early quota check (like the material). */
    UploadTicket requestUpload(UUID owner, String filename, String contentType, long sizeBytes) {
        materials.checkFileUpload(sizeBytes);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.QUIZ_IMAGE), owner);
    }

    /** Only the owner of a {@code QUIZ_IMAGE} asset; any other case is 404 (does not reveal existence). No transaction: HEAD to S3. */
    ImageView complete(UUID owner, UUID assetId) {
        AssetView found = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!isQuizImage(found) || !owner.equals(found.ownerUserId())) throw new DomainException(ErrorCode.NOT_FOUND);
        AssetView ready = assets.complete(assetId);
        return new ImageView(ready.id(), assets.downloadUrl(ready.id(), true));
    }

    /**
     * Validates a question's images: at most {@link #MAX}, no repeats, and each one either already the question's ({@code current}) or a ready
     * {@code QUIZ_IMAGE} image uploaded by {@code owner}.
     */
    void validate(List<UUID> ids, Collection<UUID> current, UUID owner, List<FieldError> errors) {
        if (ids.size() > MAX) {
            errors.add(new FieldError("images", "size"));
            return;
        }
        if (new HashSet<>(ids).size() != ids.size()) {
            errors.add(new FieldError("images", "duplicate"));
            return;
        }
        Map<UUID, AssetView> found = assets.findAll(ids.stream().filter(Objects::nonNull).toList());
        for (int i = 0; i < ids.size(); i++) {
            UUID id = ids.get(i);
            if (id == null) {
                errors.add(new FieldError("images[" + i + "]", "required"));
                continue;
            }
            if (current.contains(id)) continue;
            AssetView a = found.get(id);
            if (a == null || !isQuizImage(a) || !"READY".equals(a.status()) || !owner.equals(a.ownerUserId())) {
                errors.add(new FieldError("images[" + i + "]", "invalid"));
            }
        }
    }

    /** The images with their signed URL, in the question's order; those that no longer exist are omitted. */
    List<ImageView> views(List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        Map<UUID, AssetView> found = assets.findAll(ids);
        List<ImageView> out = new ArrayList<>();
        for (UUID id : ids) {
            AssetView a = found.get(id);
            if (a == null) continue;
            out.add(new ImageView(id, "READY".equals(a.status()) ? assets.downloadUrl(id, true) : null));
        }
        return out;
    }

    /**
     * Copies each image into a new asset of {@code owner} (another object, not a shared reference). It runs outside a transaction
     * (S3 reads and writes); before each one, the quota check, which already counts the ones copied. If anything fails, it deletes the
     * copies made and propagates the error. Returns the new id of each original.
     */
    Map<UUID, UUID> duplicate(Collection<UUID> ids, UUID owner) {
        Map<UUID, UUID> copies = new LinkedHashMap<>();
        try {
            for (UUID id : new LinkedHashSet<>(ids)) {
                AssetView source = assets.find(id).filter(QuestionImages::isQuizImage)
                        .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
                materials.checkFileUpload(source.sizeBytes());
                byte[] bytes;
                try (InputStream in = assets.open(id)) {
                    bytes = in.readAllBytes();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                AssetView copy = assets.store(bytes, new ImportRequest(source.originalFilename(), source.contentType(),
                        AssetPurpose.QUIZ_IMAGE, UploadRequest.Visibility.PRIVATE, owner));
                copies.put(id, copy.id());
            }
            return copies;
        } catch (RuntimeException e) {
            discard(copies.values());
            throw e;
        }
    }

    /**
     * Saves images brought by an imported file as private {@code QUIZ_IMAGE} assets of {@code owner}, in the same order. Like
     * {@link #duplicate}: outside a transaction, with the quota check before each one, and if anything fails it deletes those already
     * saved and propagates the error (409 {@code QUOTA_EXCEEDED}, 422 {@code ASSET_INVALID}…).
     */
    public List<UUID> storeAll(List<NewImage> images, UUID owner) {
        List<UUID> stored = new ArrayList<>();
        try {
            for (NewImage image : images) {
                materials.checkFileUpload(image.bytes().length);
                stored.add(assets.store(image.bytes(), new ImportRequest(image.filename(), image.contentType(), AssetPurpose.QUIZ_IMAGE,
                        UploadRequest.Visibility.PRIVATE, owner)).id());
            }
            return stored;
        } catch (RuntimeException e) {
            discard(stored);
            throw e;
        }
    }

    /** An image that arrives in an imported file (Moodle XML), still without an asset. */
    public record NewImage(String filename, String contentType, byte[] bytes) { }

    /** Deletes (best effort) freshly copied or imported assets that did not reach any question. */
    public void discard(Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) return;
        try {
            tx.executeWithoutResult(s -> assetIds.forEach(assets::delete));
        } catch (RuntimeException e) {
            log.warn("No se pudieron descartar las imágenes copiadas {}: {}", assetIds, e.toString());
        }
    }

    /**
     * In the current transaction: deletes the images no question and no attempt snapshot uses any more (the row now, the
     * S3 object after the commit), and returns how many.
     */
    int deleteUnreferenced(Collection<UUID> assetIds) {
        int deleted = 0;
        for (UUID id : new LinkedHashSet<>(assetIds)) {
            if (!store.imageReferenced(id) && assets.find(id).filter(QuestionImages::isQuizImage).isPresent()) {
                assets.delete(id);
                deleted++;
            }
        }
        return deleted;
    }

    private static boolean isQuizImage(AssetView a) { return AssetPurpose.QUIZ_IMAGE.name().equals(a.purpose()); }
}
