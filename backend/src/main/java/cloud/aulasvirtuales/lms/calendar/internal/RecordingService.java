package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Efecto de los avisos de RealtimeKit ya verificados (spec 2026-11-03 §5.1). Llegan sin institución: se resuelve con
 * {@code event_tenant_by_meeting} (SECURITY DEFINER + {@code definer_lookup}, V39) y el trabajo corre en su contexto, como
 * {@code MediaService.onVideoServiceWebhook}. Una reunión desconocida no hace nada. Nunca se registra el cuerpo del aviso.
 */
@Service
public class RecordingService {
    private static final Logger log = LoggerFactory.getLogger(RecordingService.class);
    /** Un nombre de archivo de la bandeja: sin separadores de ruta, sin {@code ..} y sin caracteres de control. */
    private static final Pattern FILE_NAME = Pattern.compile("^(?!\\.)[^/\\\\\\p{Cntrl}]{1,200}$");

    /** Lo que importa de un {@code recording.statusUpdate}; todo salvo {@code recordingId} y {@code status} puede faltar. */
    public record StatusPayload(UUID recordingId, String status, UUID sessionId, String outputFileName, Long fileSize, Integer durationSeconds,
                                Instant startedTime, Instant stoppedTime) { }

    private final JdbcTemplate jdbc; private final RecordingStore recordings; private final EventStore events; private final CalendarClock clock;
    private final TransactionTemplate tx; private final ApplicationEventPublisher publisher;

    RecordingService(JdbcTemplate jdbc, RecordingStore recordings, EventStore events, CalendarClock clock, PlatformTransactionManager txm,
                     ApplicationEventPublisher publisher) {
        this.jdbc = jdbc; this.recordings = recordings; this.events = events; this.clock = clock;
        this.tx = new TransactionTemplate(txm); this.publisher = publisher;
    }

    /**
     * Aplica un estado de grabación. {@code INVOKED}, {@code PAUSED} y cualquier otro estado desconocido no escriben nada. Orden
     * {@code RECORDING < UPLOADING < IMPORTING < READY}: un aviso tardío no retrocede. {@code UPLOADED} pasa a {@code IMPORTING} y, tras el
     * commit, publica {@link RecordingImportRequested}; {@code ERRORED} deja {@code FAILED} salvo que ya esté {@code READY}.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onStatusUpdate(UUID meetingId, StatusPayload p) {
        if (!handles(p.status())) return;
        UUID tenant = tenantOf(meetingId);
        if (tenant == null) return;
        TenantContext.runAs(tenant, () -> tx.executeWithoutResult(s -> apply(tenant, meetingId, p)));
    }

    /** La reunión empezó: el evento pasa a «en curso» desde ahora. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onMeetingStarted(UUID meetingId) { setLive(meetingId, clock.now()); }

    /** La reunión terminó: el evento deja de estar «en curso». */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onMeetingEnded(UUID meetingId) { setLive(meetingId, null); }

    private static boolean handles(String status) {
        return RecordingStore.RECORDING.equals(status) || RecordingStore.UPLOADING.equals(status) || "UPLOADED".equals(status) || "ERRORED".equals(status);
    }

    private UUID tenantOf(UUID meetingId) {
        UUID tenant = jdbc.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, meetingId);
        if (tenant == null) log.info("Aviso de RealtimeKit de una reunión sin evento: {}", meetingId);
        return tenant;
    }

    private void setLive(UUID meetingId, Instant since) {
        UUID tenant = tenantOf(meetingId);
        if (tenant == null) return;
        TenantContext.runAs(tenant, () -> events.setLive(meetingId, since));
    }

    private void apply(UUID tenant, UUID meetingId, StatusPayload p) {
        Optional<RecordingStore.Row> existing = recordings.findByRtkId(p.recordingId());
        UUID eventId = existing.map(RecordingStore.Row::eventId).orElseGet(() -> recordings.eventOfMeeting(meetingId).orElse(null));
        if (eventId == null) return;
        UUID id = existing.map(RecordingStore.Row::id).orElseGet(() -> recordings.insert(new RecordingStore.Row(null, eventId, p.recordingId(), meetingId,
                p.sessionId(), RecordingStore.RECORDING, null, null, null, null, null, p.startedTime(), null, null, null, null)));
        if (id == null) return;
        switch (p.status()) {
            case "UPLOADING" -> recordings.advance(id, RecordingStore.UPLOADING, patch(p, null));
            case "UPLOADED" -> uploaded(tenant, eventId, id, p);
            case "ERRORED" -> recordings.fail(id, "rtk-errored");
            default -> { /* RECORDING: la fila ya existe (o se acaba de crear) */ }
        }
    }

    private void uploaded(UUID tenant, UUID eventId, UUID id, StatusPayload p) {
        String file = p.outputFileName();
        if (file == null || !FILE_NAME.matcher(file).matches()) {
            // sin un nombre de archivo utilizable no hay clave de bandeja: queda en UPLOADING y el sondeo la cierra consultando la API
            log.warn("Grabación {} subida sin nombre de archivo utilizable", p.recordingId());
            recordings.advance(id, RecordingStore.UPLOADING, patch(p, null));
            return;
        }
        if (recordings.advance(id, RecordingStore.IMPORTING, patch(p, tenant + "/" + eventId + "/" + file))) {
            publishAfterCommit(new RecordingImportRequested(tenant, id));
        }
    }

    private static RecordingStore.Row patch(StatusPayload p, String inboxKey) {
        return new RecordingStore.Row(null, null, null, null, p.sessionId(), null, null, null, inboxKey, p.fileSize(), p.durationSeconds(),
                p.startedTime(), p.stoppedTime(), null, null, null);
    }

    /** Tras el commit de la transacción en curso (sin transacción, al momento): quien importe debe ver ya la fila en {@code IMPORTING}. */
    private void publishAfterCommit(RecordingImportRequested event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            publisher.publishEvent(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    publisher.publishEvent(event);
                } catch (RuntimeException e) {
                    // un oyente que falla no puede convertir en 500 un aviso ya confirmado; el sondeo recoge la fila IMPORTING
                    log.warn("Falló un oyente de la importación de la grabación {} ({})", event.recordingId(), e.getClass().getSimpleName());
                }
            }
        });
    }
}
