package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitException;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Entrada a la reunión de un evento (spec 2026-11-03 §4.3). Sin transacción envolvente, como {@code createRemoteUpload}: la única
 * transacción es la corta que bloquea la fila del evento para crear la reunión perezosamente. El token del participante viaja solo en la
 * respuesta: ni se guarda ni se escribe en ningún log (tampoco la respuesta de RealtimeKit).
 */
@Service
public class MeetingService {
    private static final Logger log = LoggerFactory.getLogger(MeetingService.class);
    /** Límites de {@code max_seconds} en RealtimeKit (spec §2.2). */
    private static final long MIN_SECONDS = 60, MAX_SECONDS = 86_400;

    /** {@code role}: {@code HOST} o {@code PARTICIPANT}. {@code expiresAt}: fin de la ventana de entrada, cuando vence el token. */
    public record MeetingJoin(String token, String role, Instant expiresAt, String title) {
        /** Spring MVC escribe el valor devuelto en el log (DEBUG): el token no puede salir en el texto del registro. */
        @Override
        public String toString() { return "MeetingJoin[token=****, role=" + role + ", expiresAt=" + expiresAt + ", title=" + title + "]"; }
    }

    private final EventService events; private final EventAccess access; private final EventStore store; private final Materials materials;
    private final RealtimeKitConfigProvider config; private final RealtimeKitClient client; private final UserAccounts users;
    private final CalendarClock clock; private final TransactionTemplate tx;

    MeetingService(EventService events, EventAccess access, EventStore store, Materials materials, RealtimeKitConfigProvider config,
                   RealtimeKitClient client, UserAccounts users, CalendarClock clock, PlatformTransactionManager txm) {
        this.events = events; this.access = access; this.store = store; this.materials = materials; this.config = config;
        this.client = client; this.users = users; this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public MeetingJoin join(UUID eventId) {
        EventStore.Row e = events.require(eventId, access.viewer());
        if (e.meetingProvider() == null) throw new DomainException(ErrorCode.MEETING_NOT_AVAILABLE);
        if (!materials.meetingsEnabled()) throw new DomainException(ErrorCode.MEETINGS_NOT_ENABLED);
        RealtimeKitConfig cfg = config.require();
        Instant now = clock.now(), opens = e.meetingOpensAt(), closes = e.meetingClosesAt();
        if (now.isBefore(opens) || now.isAfter(closes)) {
            throw new DomainException(ErrorCode.MEETING_CLOSED).withProperty("opensAt", opens).withProperty("closesAt", closes);
        }
        boolean host = access.canEdit(e);
        UUID userId = access.currentUser();
        try {
            UUID meetingId = e.meetingId() != null ? e.meetingId() : ensureMeeting(cfg, e, closes, now);
            String token = client.addParticipant(cfg, new AddParticipant(meetingId, userId, displayName(userId), null,
                    host ? cfg.presetHost() : cfg.presetParticipant(), closes));
            log.info("Entrada a la reunión del evento {} (usuario {}, rol {})", eventId, userId, host ? "HOST" : "PARTICIPANT");
            return new MeetingJoin(token, host ? "HOST" : "PARTICIPANT", closes, e.title());
        } catch (RealtimeKitException ex) {
            // solo el motivo corto y el estado HTTP: la excepción no lleva cuerpos ni tokens
            log.warn("RealtimeKit rechazó la entrada al evento {} ({})", eventId, ex.getMessage());
            throw new DomainException(ErrorCode.MEETING_PROVIDER_ERROR);
        }
    }

    /**
     * Crea la reunión una sola vez: bajo el bloqueo de la fila, una entrada concurrente espera y ya ve el {@code meeting_id}. La llamada REST
     * dentro del bloqueo es deliberada (es lo que garantiza una sola reunión); los límites de tiempo del cliente acotan la espera. Si falla,
     * la transacción se revierte y no queda {@code meeting_id}.
     */
    private UUID ensureMeeting(RealtimeKitConfig cfg, EventStore.Row seen, Instant closes, Instant now) {
        UUID tenantId = TenantContext.require();
        UUID id = seen.id();
        return tx.execute(s -> {
            EventStore.Row locked = store.lockForMeeting(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (locked.meetingId() != null) return locked.meetingId();
            long seconds = Math.clamp(Duration.between(now, closes).getSeconds(), MIN_SECONDS, MAX_SECONDS);
            UUID created = client.createMeeting(cfg, new CreateMeeting(seen.title(), (int) seconds, id.toString().replace("-", "") + "_",
                    tenantId + "/" + id));
            store.setMeeting(id, created);
            return created;
        });
    }

    private String displayName(UUID userId) {
        String name = users.findById(userId).map(UserAccount::displayName).orElse("");
        return name.isBlank() ? "Participante" : name;
    }
}
