package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.RecordingStatus;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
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

    /** Una grabación que sigue grabando o subiendo tanto tiempo sin avisos se consulta a la API. */
    static final Duration STALE = Duration.ofMinutes(30);
    /** Una fila {@code IMPORTING} que nadie ha tomado en este tiempo se retoma (la importación suele empezar al instante, por el aviso). */
    static final Duration IMPORT_IDLE = Duration.ofMinutes(5);
    /** Una grabación que la API no conoce y es más vieja que esto no va a aparecer. */
    static final Duration MISSING_AFTER = Duration.ofDays(7);
    /** Filas por consulta y por pasada: el sondeo de un tick queda acotado. */
    static final int SWEEP_LIMIT = 50;

    private final JdbcTemplate jdbc; private final RecordingStore recordings; private final EventStore events; private final CalendarClock clock;
    private final TransactionTemplate tx; private final ApplicationEventPublisher publisher;
    private final RealtimeKitConfigProvider config; private final RealtimeKitClient client; private final RecordingImportQueue imports;

    private final UsageMeter usage;
    private final NexoraMeetingEvents nexora;

    RecordingService(JdbcTemplate jdbc, RecordingStore recordings, EventStore events, CalendarClock clock, PlatformTransactionManager txm,
                     ApplicationEventPublisher publisher, RealtimeKitConfigProvider config, RealtimeKitClient client, RecordingImportQueue imports,
                     UsageMeter usage, NexoraMeetingEvents nexora) {
        this.usage = usage;
        this.nexora = nexora;
        this.jdbc = jdbc; this.recordings = recordings; this.events = events; this.clock = clock;
        this.tx = new TransactionTemplate(txm); this.publisher = publisher;
        this.config = config; this.client = client; this.imports = imports;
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
    public void onMeetingEnded(UUID meetingId) {
        UUID tenant = tenantOf(meetingId);
        if (tenant == null) return;
        Instant now = clock.now();
        TenantContext.runAs(tenant, () -> {
            // Minutos × participantes desde que empezó (solo si llegó el aviso de inicio). Solo mide quien reclama la fila: un aviso de fin
            // repetido o el barrido de la otra réplica a la vez ya no la encuentran «en curso» con ese inicio.
            events.liveByMeeting(meetingId).ifPresent(live -> { if (events.claimLive(live.eventId(), live.liveSince())) meter(tenant, live, now); });
            events.setLive(meetingId, null);
        });
    }

    /** Minutos de reunión = duración real (acotada a la planificada más 2 h) × personas que entraron; se redondea hacia arriba (ADR-0101). */
    private void meter(UUID tenant, EventStore.LiveMeeting live, Instant end) {
        long seconds = Math.max(0, Duration.between(live.liveSince(), end).getSeconds());
        long cap = live.durationMinutes() * 60L + 7200;
        int minutes = (int) Math.max(1, (Math.min(seconds, cap) + 59) / 60);
        int participants = events.countJoins(live.meetingId());
        if (participants > 0) usage.addMeetingMinutes(tenant, minutes * participants);
    }

    /**
     * Function: sweep
     *
     * Safety net for lost notices, in the current tenant ({@code CalendarJobs.tick} calls it inside {@code runAs}). Each row and each
     * step is isolated: a failure is logged and does not stop the rest.
     *
     * 1. {@code RECORDING}/{@code UPLOADING} unchanged for 30 min: the API is asked and the answer applied as if the webhook had arrived;
     *    if the API does not know it and it is older than 7 days, {@code FAILED rtk-missing}.
     * 2. {@code IMPORTING} that nobody holds (lease expired): its import is queued. Without RealtimeKit configured neither (1) nor (2) run.
     * 3. NEXORA meetings whose window closed and were not reconciled yet, and NEXORA events "live" for longer than their duration plus
     *    2 h: reconciled with Nexora's sessions ({@link NexoraMeetingEvents#reconcile}), which meters the missing ones, clears the mark
     *    and stamps the meeting (independent of the webhooks).
     * 4. Other events "live" for longer than their duration plus 2 h: the "ended" notice did not arrive; RealtimeKit ones are metered
     *    with the estimate and all are cleared (NEXORA ones only through step 3).
     *
     * Parameters:
     *   now - current instant.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void sweep(Instant now) {
        RealtimeKitConfig cfg = config.current();
        if (cfg.isConfigured()) {
            guarded("sondeo de grabaciones", () -> pollStale(cfg, now));
            guarded("importaciones pendientes", this::resumeImports);
        }
        guarded("conciliación de reuniones de Nexora", () -> nexora.reconcile(now));
        guarded("eventos en curso", () -> {
            // No "ended" notice: the planned duration is metered (it is what was expected) and the mark cleared. Each row is claimed before
            // metering it: both replicas run this sweep and, without the claim, both metered the same meeting.
            UUID tenant = TenantContext.require();
            for (EventStore.LiveMeeting live : events.staleLive(now)) {
                if (events.claimLive(live.eventId(), live.liveSince())) meter(tenant, live, live.liveSince().plus(Duration.ofMinutes(live.durationMinutes())));
            }
            int cleared = events.clearStaleLive(now);   // the ones without a meeting (not metered)
            if (cleared > 0) log.info("{} eventos en curso sin aviso de fin: limpiados", cleared);
        });
    }

    private void pollStale(RealtimeKitConfig cfg, Instant now) {
        for (RecordingStore.Row r : recordings.stale(Set.of(RecordingStore.RECORDING, RecordingStore.UPLOADING), now.minus(STALE), SWEEP_LIMIT)) {
            guarded("grabación " + r.id(), () -> poll(cfg, r, now));
        }
    }

    private void poll(RealtimeKitConfig cfg, RecordingStore.Row r, Instant now) {
        recordings.touch(r.id());   // antes de consultar: aunque la API falle o no cambie nada, la fila cede el turno a las demás
        Optional<RecordingStatus> found = client.recording(cfg, r.rtkRecordingId());
        if (found.isEmpty()) {
            if (r.createdAt().isBefore(now.minus(MISSING_AFTER))) recordings.fail(r.id(), "rtk-missing");
            return;
        }
        RecordingStatus s = found.get();
        onStatusUpdate(r.rtkMeetingId(), new StatusPayload(r.rtkRecordingId(), s.status(), r.rtkSessionId(), s.outputFileName(), s.fileSize(),
                s.durationSeconds(), s.startedTime(), s.stoppedTime()));
    }

    private void resumeImports() {
        UUID tenant = TenantContext.require();
        for (RecordingStore.Row r : recordings.importable(IMPORT_IDLE, SWEEP_LIMIT)) {
            if (!imports.submit(tenant, r.id())) return;
        }
    }

    private static void guarded(String what, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            log.warn("Fallo en {} ({})", what, e.getClass().getSimpleName());
        }
    }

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
        // Minutos de grabación (ADR-0101): la primera vez que se conoce la duración, redondeando hacia arriba.
        if (p.durationSeconds() != null && p.durationSeconds() > 0 && recordings.markBilled(id, p.durationSeconds())) {
            usage.addRecordingMinutes(tenant, (p.durationSeconds() + 59) / 60);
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
