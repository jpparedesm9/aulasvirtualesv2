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
 * Imágenes de las preguntas ({@code QUIZ_IMAGE}): privadas, como el material del curso (se sirven con un GET firmado de 10 min), y
 * en la cuota de archivos de la institución. Hasta {@link #MAX} por pregunta, que se muestran tras el enunciado. Una imagen que ya no
 * usa ninguna pregunta ni ninguna foto de intento se borra.
 */
@Component
public class QuestionImages {

    private static final Logger log = LoggerFactory.getLogger(QuestionImages.class);

    public static final int MAX = 5;

    /** Una imagen de la pregunta con su URL firmada (nula si el asset ya no está listo). */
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

    /** Ticket PRIVATE de propósito {@code QUIZ_IMAGE}; antes, la comprobación temprana de la cuota (como el material). */
    UploadTicket requestUpload(UUID owner, String filename, String contentType, long sizeBytes) {
        materials.checkFileUpload(sizeBytes);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.QUIZ_IMAGE), owner);
    }

    /** Solo el dueño de un asset {@code QUIZ_IMAGE}; cualquier otro caso es 404 (no revela existencia). Sin transacción: HEAD a S3. */
    ImageView complete(UUID owner, UUID assetId) {
        AssetView found = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!isQuizImage(found) || !owner.equals(found.ownerUserId())) throw new DomainException(ErrorCode.NOT_FOUND);
        AssetView ready = assets.complete(assetId);
        return new ImageView(ready.id(), assets.downloadUrl(ready.id(), true));
    }

    /**
     * Valida las imágenes de una pregunta: a lo más {@link #MAX}, sin repetir, y cada una ya de la pregunta ({@code current}) o una
     * imagen {@code QUIZ_IMAGE} lista que subió {@code owner}.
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

    /** Las imágenes con su URL firmada, en el orden de la pregunta; las que ya no existen se omiten. */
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
     * Copia cada imagen en un asset nuevo de {@code owner} (otro objeto, no una referencia compartida). Va fuera de transacción
     * (lecturas y escrituras en S3); antes de cada una, la comprobación de la cuota, que ya cuenta las copiadas. Si algo falla, borra las
     * copias hechas y propaga el error. Devuelve el id nuevo de cada original.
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
     * Guarda imágenes que trae un archivo importado como assets {@code QUIZ_IMAGE} privados de {@code owner}, en el mismo orden. Como
     * {@link #duplicate}: fuera de transacción, con la comprobación de la cuota antes de cada una, y si algo falla borra las ya
     * guardadas y propaga el error (409 {@code QUOTA_EXCEEDED}, 422 {@code ASSET_INVALID}…).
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

    /** Una imagen que llega en un archivo importado (Moodle XML), aún sin asset. */
    public record NewImage(String filename, String contentType, byte[] bytes) { }

    /** Borra (de mejor esfuerzo) assets recién copiados o importados que no llegaron a ninguna pregunta. */
    public void discard(Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) return;
        try {
            tx.executeWithoutResult(s -> assetIds.forEach(assets::delete));
        } catch (RuntimeException e) {
            log.warn("No se pudieron descartar las imágenes copiadas {}: {}", assetIds, e.toString());
        }
    }

    /**
     * En la transacción en curso: borra las imágenes que ya no usa ninguna pregunta ni ninguna foto de intento (la fila ya, el
     * objeto de S3 tras el commit), y devuelve cuántas.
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
