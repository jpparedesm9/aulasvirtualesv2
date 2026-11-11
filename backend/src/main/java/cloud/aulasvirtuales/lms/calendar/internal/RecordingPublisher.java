package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.Assets.StreamUrl;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * API del docente sobre las grabaciones de un evento (spec 2026-11-03 §5.6): ver, reproducir, publicar en el curso y borrar. Todo exige
 * poder editar el evento (403) y que la grabación sea de ese evento (404). Sin transacción envolvente: publicar es transaccional dentro de
 * {@code material} y la URL de reproducción no se registra en ningún log.
 */
@Service
public class RecordingPublisher {
    /** Lo que se muestra de una grabación; {@code error} es un motivo corto, nunca un cuerpo de RealtimeKit. */
    public record RecordingView(UUID id, String status, String error, Instant startedAt, Instant stoppedAt, Integer durationSeconds, Long sizeBytes,
                                UUID publishedItemId) { }

    private final EventService events; private final EventAccess access; private final RecordingStore recordings; private final Materials materials;
    private final Assets assets; private final TransactionTemplate tx;

    RecordingPublisher(EventService events, EventAccess access, RecordingStore recordings, Materials materials, Assets assets,
                       PlatformTransactionManager txm) {
        this.events = events; this.access = access; this.recordings = recordings; this.materials = materials; this.assets = assets;
        this.tx = new TransactionTemplate(txm);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<RecordingView> list(UUID eventId) {
        editableEvent(eventId);
        return recordings.byEvent(eventId).stream().map(r -> new RecordingView(r.id(), r.status(), r.error(), r.startedAt(), r.stoppedAt(),
                r.durationSeconds(), r.sizeBytes(), r.publishedItemId())).toList();
    }

    /** 409 {@code RECORDING_NOT_READY} si aún no está importada. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StreamUrl playback(UUID eventId, UUID recordingId) {
        editableEvent(eventId);
        RecordingStore.Row r = recording(eventId, recordingId);
        return assets.streamUrl(readyAsset(r));
    }

    /**
     * Publica la grabación como vídeo S3 en una sección del curso del evento y devuelve el ítem. {@code sectionId} nulo = la unidad del evento.
     * Orden de las comprobaciones: el evento tiene curso, hay sección (la pedida o la del evento; si no, 422 {@code VALIDATION}), la grabación
     * está {@code READY}, aún no está publicada. Dos publicaciones simultáneas: gana una; la otra recibe
     * {@code RECORDING_ALREADY_PUBLISHED} del índice único del vídeo y no deja nada creado.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UUID publish(UUID eventId, UUID recordingId, UUID sectionId, String title) {
        EventStore.Row e = editableEvent(eventId);
        if (e.courseId() == null) throw new DomainException(ErrorCode.EVENT_WITHOUT_COURSE);
        UUID section = sectionId != null ? sectionId : e.sectionId();
        if (section == null) throw new DomainException(ErrorCode.VALIDATION);
        RecordingStore.Row r = recording(eventId, recordingId);
        UUID assetId = readyAsset(r);
        if (r.publishedItemId() != null) throw new DomainException(ErrorCode.RECORDING_ALREADY_PUBLISHED);
        long size = r.sizeBytes() != null ? r.sizeBytes() : assets.find(assetId).map(AssetView::sizeBytes).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID itemId = materials.publishRecording(e.courseId(), section, assetId, title, size, r.durationSeconds(), access.currentUser());
        // publicar es idempotente en material (el mismo ítem); quien anota primero gana y la otra petición no se lleva el ítem
        if (!recordings.setPublished(recordingId, itemId)) throw new DomainException(ErrorCode.RECORDING_ALREADY_PUBLISHED);
        return itemId;
    }

    /**
     * Borra una grabación sin publicar y terminada ({@code READY} o {@code FAILED}; otra, 409 {@code RECORDING_NOT_READY}): la fila y su asset (el objeto, tras el commit). Una publicada es el vídeo de un curso y se borra desde
     * allí ({@code RECORDING_PUBLISHED}); su fila cae sola con el asset.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void delete(UUID eventId, UUID recordingId) {
        access.requireCourseWritable(editableEvent(eventId).courseId());
        RecordingStore.Row r = recording(eventId, recordingId);
        if (r.publishedItemId() != null) throw new DomainException(ErrorCode.RECORDING_PUBLISHED);
        // solo una terminada (READY) o fallida: borrar una fila viva competiría con quien la está importando
        if (!RecordingStore.READY.equals(r.status()) && !RecordingStore.FAILED.equals(r.status())) throw new DomainException(ErrorCode.RECORDING_NOT_READY);
        try {
            tx.executeWithoutResult(s -> {
                if (r.assetId() != null) assets.delete(r.assetId());   // la fila cae con el asset (ON DELETE CASCADE)
                recordings.delete(recordingId);
            });
        } catch (DataIntegrityViolationException ex) {
            // el asset ya es el vídeo de un ítem aunque la fila no lo anotara (cayó entre publicar y anotar): se borra desde el curso
            throw new DomainException(ErrorCode.RECORDING_PUBLISHED);
        }
    }

    /** 404 si el evento no existe o no se ve; 403 si se ve pero no se edita. */
    private EventStore.Row editableEvent(UUID eventId) {
        EventStore.Row e = events.require(eventId);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        return e;
    }

    private RecordingStore.Row recording(UUID eventId, UUID recordingId) {
        return recordings.find(recordingId).filter(r -> r.eventId().equals(eventId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private static UUID readyAsset(RecordingStore.Row r) {
        if (!RecordingStore.READY.equals(r.status()) || r.assetId() == null) throw new DomainException(ErrorCode.RECORDING_NOT_READY);
        return r.assetId();
    }
}
