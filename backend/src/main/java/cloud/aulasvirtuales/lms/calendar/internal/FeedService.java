package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * El enlace de suscripción del usuario ACTUAL (nunca el de otro: el id sale de la sesión). El token solo existe en la respuesta de
 * {@link #create}; ni se guarda ni se registra, solo su hash.
 */
@Service
public class FeedService {
    public record Created(String url, String webcalUrl, Instant createdAt) { }
    public record Status(boolean active, Instant createdAt, Instant lastUsedAt) { }

    private final FeedStore store; private final EventAccess access; private final TenantLookup tenants;
    FeedService(FeedStore store, EventAccess access, TenantLookup tenants) { this.store = store; this.access = access; this.tenants = tenants; }

    /** Crea el enlace o, si ya había uno, lo rota: el anterior deja de servir. */
    @Transactional
    public Created create() {
        UUID user = access.currentUser();
        String token = FeedTokens.newToken();
        store.replace(user, FeedTokens.hash(token));
        String rest = tenants.require().primaryHostname() + "/api/public/calendar/feed/" + token + ".ics";
        return new Created("https://" + rest, "webcal://" + rest, store.find(user).orElseThrow().createdAt());
    }

    @Transactional(readOnly = true)
    public Status status() {
        return store.find(access.currentUser()).map(f -> new Status(true, f.createdAt(), f.lastUsedAt())).orElse(new Status(false, null, null));
    }

    /** Desactiva el enlace; si no había, no hace nada. */
    @Transactional
    public void revoke() { store.delete(access.currentUser()); }
}
