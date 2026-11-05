package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.RecordingStore.Row;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.RecordingStatus;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Importa la grabación de una reunión a la biblioteca (spec 2026-11-03 §5.3): mueve el archivo de la bandeja de RealtimeKit a un asset
 * {@code COURSE_VIDEO} privado del docente que creó el evento y le avisa. Lo ejecuta el hilo {@code calendar-import-*} (oyente de
 * {@link RecordingImportRequested}) o el sondeo; nunca lanza.
 *
 * <p><b>Un solo importador por fila.</b> No se retiene ningún bloqueo durante el trabajo (una descarga puede durar 30 min): una
 * transacción corta bloquea la fila ({@code FOR UPDATE SKIP LOCKED}), la <i>arrienda</i> dejando {@code updated_at} 45 min en el futuro
 * y se cierra; el trabajo corre fuera de toda transacción. Una fila con {@code updated_at <= now()} está libre (recién creada por el
 * webhook, o liberada por un intento fallido); una arrendada la salta cualquier otro {@code run}. Si el proceso cae, la fila es elegible
 * para el sondeo ~50 min después de arrendarla (45 de arrendamiento + 5 de reposo) y, con el tick de 15 min, hasta ~65 min: eso vale solo
 * para una caída del importador. Un intento fallido registrado libera el arrendamiento y se reintenta en ≈5–20 min (reposo de 5 min + tick).
 *
 * <p><b>Idempotencia.</b> En cuanto el asset existe se guarda su id en la fila ({@link RecordingStore#attachAsset}) y solo luego pasa a
 * {@code READY}: si cae entre medias, el reintento ve el asset y salta la importación. La ventana entre crear el asset y guardar su id
 * (dos escrituras en sistemas distintos) no se puede cerrar: un fallo justo ahí deja un asset huérfano y el reintento importa otro;
 * se acepta, pues el origen ya se borró y el caso es rarísimo. Si al guardar el id o al pasar a {@code READY} la fila ya no es de esta
 * ejecución (el evento se borró durante la importación, o un segundo importador terminó antes tras vencer el arrendamiento), el asset que
 * ella creó se borra ({@link #discard}); el que la fila ya referencia nunca.
 *
 * <p><b>Errores.</b> El motivo se guarda como {@code <código>#<n>} con n = intentos fallidos; al décimo la fila queda {@code FAILED} con el
 * código solo. Toda salida inesperada tras el arrendamiento (una excepción cualquiera) cuenta como {@code import-failed}; un evento que ya no
 * existe deja {@code FAILED event-missing} al instante. El aviso al docente es de cortesía: si falla, la grabación queda {@code READY}
 * igualmente. Códigos: {@code inbox-error} (fallo de almacenamiento que no es «el objeto no existe»: no se baja por URL, un 403 o una red
 * caída hay que verlos), {@code import-failed}, {@code download-failed}, y {@code download-expired} (sin URL vigente: {@code FAILED} ya,
 * no se reintenta). Una fila sin clave de bandeja va directa a la API. Solo se registra la clase de la excepción y el id de la grabación,
 * jamás una URL.
 */
@Component
class RecordingImportJob {
    private static final Logger log = LoggerFactory.getLogger(RecordingImportJob.class);
    static final int MAX_ATTEMPTS = 10;
    /** Más que el plazo de la descarga por URL (30 min) y la copia: un arrendamiento no puede vencer con el trabajo en marcha. */
    static final Duration LEASE = Duration.ofMinutes(45);
    private static final int MAX_TITLE = 100;

    private final RecordingStore recordings; private final EventStore events; private final Assets assets; private final RealtimeKitClient client;
    private final RealtimeKitConfigProvider config; private final RecordingSourceFallback fallback; private final EventNotifier notifier;
    private final CalendarClock clock; private final TransactionTemplate tx, isolated; private final Materials materials;

    RecordingImportJob(RecordingStore recordings, EventStore events, Assets assets, RealtimeKitClient client, RealtimeKitConfigProvider config,
                       RecordingSourceFallback fallback, EventNotifier notifier, CalendarClock clock, PlatformTransactionManager txm, Materials materials) {
        this.materials = materials;
        this.recordings = recordings; this.events = events; this.assets = assets; this.client = client; this.config = config;
        this.fallback = fallback; this.notifier = notifier; this.clock = clock; this.tx = new TransactionTemplate(txm);
        this.isolated = new TransactionTemplate(txm);
        this.isolated.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void run(UUID tenantId, UUID recordingId) {
        try {
            TenantContext.runAs(tenantId, () -> work(recordingId));
        } catch (RuntimeException e) {
            log.warn("Importación de la grabación {} interrumpida ({})", recordingId, e.getClass().getSimpleName());
        }
    }

    private void work(UUID id) {
        RealtimeKitConfig cfg = config.current();
        if (!cfg.isConfigured()) {
            log.info("RealtimeKit sin configurar: la grabación {} espera", id);
            return;
        }
        Row row = tx.execute(s -> claim(id));
        if (row == null) return;
        try {
            process(cfg, row);
        } catch (RuntimeException e) {
            // cualquier salida inesperada tras el arrendamiento cuenta como intento: libera la fila y, al décimo, la deja FAILED
            attempt(row, "import-failed", e);
        }
    }

    private void process(RealtimeKitConfig cfg, Row row) {
        EventStore.Row event = events.find(row.eventId()).orElse(null);
        if (event == null) {
            log.warn("La grabación {} ya no tiene evento", row.id());
            tx.executeWithoutResult(s -> recordings.fail(row.id(), "event-missing"));
            return;
        }
        boolean created = row.assetId() == null;   // ¿lo crea ESTA ejecución? solo ese asset es nuestro para borrarlo
        UUID assetId = created ? importAsset(cfg, row, event) : row.assetId();
        if (assetId == null) return;   // el fallo ya quedó anotado, o la fila ya no es nuestra y el asset se descartó
        Boolean ready = tx.execute(s -> recordings.ready(row.id(), assetId));
        if (!Boolean.TRUE.equals(ready)) {
            if (created) discard(row.id(), assetId, "la fila ya no estaba pendiente de importar");
            return;
        }
        // el aviso es de cortesía y va aparte: si falla, la grabación ya está READY y no se revierte
        try {
            tx.executeWithoutResult(s -> notifier.recordingReady(event));
        } catch (RuntimeException e) {
            log.warn("Aviso de grabación lista no publicado para {} ({})", row.id(), e.getClass().getSimpleName());
        }
        autoPublish(row, event, assetId);
    }

    private Row claim(UUID id) {
        Optional<Row> locked = recordings.lockImporting(id);
        return locked.isPresent() && recordings.lease(id, LEASE) ? locked.get() : null;
    }

    /** El id del asset ya guardado en la fila, o {@code null} si falló (anotado). */
    private UUID importAsset(RealtimeKitConfig cfg, Row row, EventStore.Row event) {
        ImportRequest request = new ImportRequest(fileName(event), "video/mp4", AssetPurpose.COURSE_VIDEO, UploadRequest.Visibility.PRIVATE,
                event.createdBy());
        AssetView view = null;
        if (row.inboxKey() != null && !row.inboxKey().isBlank()) {   // sin clave de bandeja no hay nada que mirar allí: directo a la API
            try {
                view = assets.importFromBucket(cfg.inboxBucket(), row.inboxKey(), cfg.inboxAccessKey(), cfg.inboxSecretKey(), request);
            } catch (DomainException e) {
                if (e.code() != ErrorCode.NOT_FOUND) {
                    attempt(row, "import-failed", e);
                    return null;
                }
            } catch (RuntimeException e) {
                attempt(row, "inbox-error", e);
                return null;
            }
        }
        if (view == null) {
            view = download(cfg, row, request);   // el objeto no está en la bandeja: la API autenticada da una URL firmada
            if (view == null) return null;
        }
        UUID assetId = view.id();
        if (!Boolean.TRUE.equals(tx.execute(s -> recordings.attachAsset(row.id(), assetId)))) {
            // la fila desapareció (evento borrado durante la importación) o la superó otro importador: el asset recién creado no lo referencia nadie
            discard(row.id(), assetId, "la fila cambió mientras se importaba");
            return null;
        }
        return assetId;
    }

    /**
     * Publica sola la grabación READY en la unidad del evento (visible a los estudiantes), si el evento tiene curso y unidad. Es de cortesía y va
     * aparte, como el aviso: un fallo (cuota de vídeo llena, unidad borrada…) se registra y la grabación queda READY para publicarla a mano.
     */
    private void autoPublish(Row row, EventStore.Row event, UUID assetId) {
        if (event.courseId() == null || event.sectionId() == null) return;
        try {
            long size = row.sizeBytes() != null ? row.sizeBytes() : assets.find(assetId).map(AssetView::sizeBytes).orElse(0L);
            String title = event.title().length() > MAX_TITLE ? event.title().substring(0, MAX_TITLE).trim() : event.title();
            UUID itemId = materials.publishRecordingAsSystem(event.courseId(), event.sectionId(), assetId, title, size, row.durationSeconds(), event.createdBy());
            tx.executeWithoutResult(s -> recordings.setPublished(row.id(), itemId));
            log.info("Grabación {} publicada sola en la unidad del evento {}", row.id(), event.id());
        } catch (RuntimeException e) {
            log.warn("Grabación {} no se publicó sola ({}): queda lista para publicar a mano", row.id(), e.getClass().getSimpleName());
        }
    }

    /**
     * Borra el asset que esta ejecución acaba de crear y que la fila no ha adoptado: sin esto quedaría huérfano para siempre (en {@code asset} y en
     * R2; ningún barrido cubre un {@code COURSE_VIDEO} listo). Va en su propia transacción y nunca lanza: si algún día el asset ya respalda un
     * vídeo publicado, el borrado fallará por la FK y solo se registra. Si la fila existe y ya referencia ese asset (otro importador lo adoptó
     * entre medias) no se toca. Se registra solo la clase de la excepción y los ids, jamás una URL.
     */
    private void discard(UUID recordingId, UUID assetId, String reason) {
        try {
            Row current = recordings.find(recordingId).orElse(null);
            if (current != null && assetId.equals(current.assetId())) return;
            isolated.executeWithoutResult(s -> assets.delete(assetId));
            log.warn("Grabación {}: {}; se borró el asset {} recién importado", recordingId, reason, assetId);
        } catch (RuntimeException e) {
            log.warn("Grabación {}: {}; no se pudo borrar el asset {} recién importado ({})", recordingId, reason, assetId, e.getClass().getSimpleName());
        }
    }

    /** La URL de descarga sale SOLO de la API autenticada, nunca del aviso del webhook, y no se escribe en ningún log. */
    private AssetView download(RealtimeKitConfig cfg, Row row, ImportRequest request) {
        Optional<RecordingStatus> status;
        try {
            status = client.recording(cfg, row.rtkRecordingId());
        } catch (RuntimeException e) {
            attempt(row, "download-failed", e);
            return null;
        }
        if (status.isEmpty()) {
            attempt(row, "download-failed", null);
            return null;
        }
        String url = status.get().downloadUrl();
        Instant expiry = status.get().downloadUrlExpiry();
        if (url == null || url.isBlank() || (expiry != null && !expiry.isAfter(clock.now()))) {
            log.warn("La grabación {} no tiene una URL de descarga vigente", row.id());
            tx.executeWithoutResult(s -> recordings.fail(row.id(), "download-expired"));
            return null;
        }
        try {
            return fallback.fetch(URI.create(url), request);
        } catch (RuntimeException e) {
            attempt(row, "download-failed", e);
            return null;
        }
    }

    private void attempt(Row row, String code, Throwable cause) {
        int n = attempts(row.error()) + 1;
        log.warn("Importación de la grabación {} fallida: {} #{}{}", row.id(), code, n, cause == null ? "" : " (" + cause.getClass().getSimpleName() + ")");
        tx.executeWithoutResult(s -> {
            if (n >= MAX_ATTEMPTS) recordings.fail(row.id(), code);
            else recordings.recordAttempt(row.id(), code + "#" + n);
        });
    }

    static int attempts(String error) {
        if (error == null) return 0;
        int i = error.lastIndexOf('#');
        if (i < 0) return 0;
        try {
            return Math.max(0, Integer.parseInt(error.substring(i + 1)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** {@code <título>-<yyyy-MM-dd>.mp4}, con la fecha en la zona del evento. Assets termina de limpiar el nombre. */
    static String fileName(EventStore.Row e) {
        String title = e.title().replaceAll("[\\p{Cntrl}/\\\\]", " ").replaceAll("\\s+", " ").trim();
        if (title.length() > MAX_TITLE) title = title.substring(0, MAX_TITLE).trim();
        if (title.isEmpty()) title = "Grabación";
        return title + "-" + e.startsAt().atZone(ZoneId.of(e.timezone())).toLocalDate() + ".mp4";
    }
}
