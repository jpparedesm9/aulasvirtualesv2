package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitException;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitProperties;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MeetingService
 *
 * Entrada a la reunión de un evento (spec 2026-11-03 §4.3). Sin transacción envolvente, como {@code createRemoteUpload}: la única
 * transacción es la del creador de la reunión, que bloquea la fila del evento mientras llama a RealtimeKit (ver
 * {@link #ensureMeeting}); quien espera a que otro la cree no retiene ninguna conexión. El token del participante viaja solo en la
 * respuesta: ni se guarda ni se escribe en ningún log (tampoco la respuesta de RealtimeKit).
 */
@Service
public class MeetingService {
    private static final Logger log = LoggerFactory.getLogger(MeetingService.class);
    /**
     * Constants: límites de max_seconds
     *
     * Límites de {@code max_seconds} en RealtimeKit (spec §2.2): {@code MIN_SECONDS} y {@code MAX_SECONDS}.
     */
    private static final long MIN_SECONDS = 60, MAX_SECONDS = 86_400;
    private static final long BUSY_RETRY_MILLIS = 200;

    /**
     * Class: MeetingJoin
     *
     * Credenciales de entrada. {@code role}: {@code HOST} o {@code PARTICIPANT}. {@code expiresAt}: fin de la ventana de entrada,
     * cuando vence el token. El {@code toString} oculta el token.
     */
    public record MeetingJoin(String token, String role, Instant expiresAt, String title, boolean recordingAllowed) {
        /** Spring MVC escribe el valor devuelto en el log (DEBUG): el token no puede salir en el texto del registro. */
        @Override
        public String toString() { return "MeetingJoin[token=****, role=" + role + ", expiresAt=" + expiresAt + ", title=" + title + ", recordingAllowed=" + recordingAllowed + "]"; }
    }

    private final EventService events; private final EventAccess access; private final EventStore store; private final Materials materials;
    private final RealtimeKitConfigProvider config; private final RealtimeKitClient client; private final UserAccounts users;
    private final CalendarClock clock; private final TransactionTemplate tx; private final RealtimeKitProperties props;
    private final Entitlements entitlements; private final ApplicationEventPublisher publisher;

    MeetingService(EventService events, EventAccess access, EventStore store, Materials materials, RealtimeKitConfigProvider config,
                   RealtimeKitClient client, UserAccounts users, CalendarClock clock, PlatformTransactionManager txm,
                   RealtimeKitProperties props, Entitlements entitlements, ApplicationEventPublisher publisher) {
        this.events = events; this.access = access; this.store = store; this.materials = materials; this.config = config;
        this.client = client; this.users = users; this.clock = clock; this.entitlements = entitlements;
        this.tx = new TransactionTemplate(txm); this.props = props; this.publisher = publisher;
    }

    /**
     * Function: join
     *
     * Registra la entrada de la persona actual a la reunión del evento y devuelve el token de participante de RealtimeKit.
     *
     * Orden de las comprobaciones: el evento debe ser visible para quien llama y tener reunión en línea (si no,
     * MEETING_NOT_AVAILABLE); el módulo de reuniones debe estar habilitado (MEETINGS_NOT_ENABLED); debe quedar cupo mensual de
     * minutos (solo corta si los cupos se imponen); y la hora debe estar dentro de la ventana de entrada (MEETING_CLOSED con
     * {@code opensAt} y {@code closesAt}). Quien puede editar el evento entra con el preset de anfitrión; el resto, de participante.
     * La reunión se crea en la primera entrada ({@link #ensureMeeting}). Cada entrada, también un reingreso, se registra para medir
     * minutos por participante y la asistencia del certificado, y en eventos de curso publica {@link MeetingJoined}.
     *
     * Sin transacción envolvente ({@code NOT_SUPPORTED}).
     *
     * Parameters:
     *
     *    eventId - Evento con reunión en línea.
     *
     * Returns:
     *
     *    Token, rol, fin de la ventana, título y si la grabación está permitida por el plan.
     *
     * Throws:
     *
     *    DomainException MEETING_PROVIDER_ERROR si RealtimeKit rechaza la entrada.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public MeetingJoin join(UUID eventId) {
        EventStore.Row e = events.require(eventId, access.viewer());
        if (e.meetingProvider() == null) throw new DomainException(ErrorCode.MEETING_NOT_AVAILABLE);
        if (!materials.meetingsEnabled()) throw new DomainException(ErrorCode.MEETINGS_NOT_ENABLED);
        entitlements.requireMeetingMinutes();   // cupo mensual de minutos (ADR-0101); solo corta si los cupos se imponen
        RealtimeKitConfig cfg = config.require();
        Instant now = clock.now(), opens = e.meetingOpensAt(), closes = e.meetingClosesAt();
        if (now.isBefore(opens) || now.isAfter(closes)) {
            throw new DomainException(ErrorCode.MEETING_CLOSED).withProperty("opensAt", opens).withProperty("closesAt", closes);
        }
        boolean host = access.canEdit(e);
        UUID userId = access.currentUser();
        try {
            UUID meetingId = e.meetingId() != null ? e.meetingId() : ensureMeeting(cfg, eventId, now);
            String token = client.addParticipant(cfg, new AddParticipant(meetingId, userId, displayName(userId), null,
                    host ? cfg.presetHost() : cfg.presetParticipant(), closes));
            // para medir minutos × participantes al terminar (ADR-0101) y la asistencia del certificado (por evento, spec frente C §4.2)
            store.recordJoin(TenantContext.require(), eventId, meetingId, userId);
            // un acto de la persona en un evento de curso (certificado: asistencia); sin transacción envolvente, el oyente abre la suya
            if (e.courseId() != null) publisher.publishEvent(new MeetingJoined(eventId, e.courseId(), userId));
            log.info("Entrada a la reunión del evento {} (usuario {}, rol {})", eventId, userId, host ? "HOST" : "PARTICIPANT");
            return new MeetingJoin(token, host ? "HOST" : "PARTICIPANT", closes, e.title(), entitlements.recordingAllowed(TenantContext.require()));
        } catch (RealtimeKitException ex) {
            // solo el motivo corto y el estado HTTP: la excepción no lleva cuerpos ni tokens
            log.warn("RealtimeKit rechazó la entrada al evento {} ({})", eventId, ex.getMessage());
            throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
        }
    }

    /**
     * Function: ensureMeeting
     *
     * Devuelve la reunión del evento, creándola si aún no existe. Solo UNA entrada la crea: la que logra bloquear la fila del evento
     * ({@code FOR UPDATE SKIP LOCKED}) y llama a RealtimeKit con esa transacción abierta (deliberado: el bloqueo es lo que garantiza una sola
     * reunión, y solo el creador retiene una conexión del pool durante la llamada REST, acotada por los tiempos del cliente). Las demás ven
     * la fila ocupada, NO esperan dentro de la base de datos y duermen fuera de toda transacción hasta que el {@code meeting_id} aparece
     * (o vence el plazo: {@code requestTimeout + 5 s}, 502). Si la creación falla se revierte y no queda {@code meeting_id}.
     * Aceptado: si RealtimeKit llegó a crear la reunión pero el commit o {@code setMeeting} falla (o el cliente agota el tiempo después de que
     * RealtimeKit la creó), la reunión queda huérfana y la siguiente entrada crea otra; el coste está acotado por {@code max_seconds}
     * (la grabación no empieza sola).
     */
    private UUID ensureMeeting(RealtimeKitConfig cfg, UUID id, Instant now) {
        UUID tenantId = TenantContext.require();
        long deadline = System.nanoTime() + props.requestTimeout().plusSeconds(5).toNanos();
        while (true) {
            EventStore.Row current = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (current.meetingId() != null) return current.meetingId();
            UUID meetingId = tx.execute(s -> {
                Optional<EventStore.Row> locked = store.tryLockForMeeting(id);
                if (locked.isEmpty()) return null;   // ocupada por otro creador (o borrada: el siguiente find lo distingue)
                EventStore.Row row = locked.get();
                if (row.meetingId() != null) return row.meetingId();
                long seconds = Math.clamp(Duration.between(now, row.meetingClosesAt()).getSeconds(), MIN_SECONDS, MAX_SECONDS);
                UUID created = client.createMeeting(cfg, new CreateMeeting(row.title(), (int) seconds, id.toString().replace("-", "") + "_",
                        tenantId + "/" + id));
                store.setMeeting(id, created);
                return created;
            });
            if (meetingId != null) return meetingId;
            if (System.nanoTime() - deadline >= 0) throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
            try {
                Thread.sleep(BUSY_RETRY_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
            }
        }
    }

    private String displayName(UUID userId) {
        String name = users.findById(userId).map(UserAccount::displayName).orElse("");
        return name.isBlank() ? "Participante" : name;
    }
}
