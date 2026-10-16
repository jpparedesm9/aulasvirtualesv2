package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * El enlace de suscripción del usuario ACTUAL (nunca el de otro: el id sale de la sesión). El token solo existe en la respuesta de
 * {@link #create}; ni se guarda ni se registra, solo su hash. {@link #render} es el lado público: sin sesión, el usuario sale del token.
 */
@Service
public class FeedService {
    public record Created(String url, String webcalUrl, Instant createdAt) { }
    public record Status(boolean active, Instant createdAt, Instant lastUsedAt) { }

    private final FeedStore store; private final EventAccess access; private final TenantLookup tenants;
    private final CalendarQueryService queries; private final UserAccounts users; private final CalendarClock clock;
    FeedService(FeedStore store, EventAccess access, TenantLookup tenants, CalendarQueryService queries, UserAccounts users, CalendarClock clock) {
        this.store = store; this.access = access; this.tenants = tenants; this.queries = queries; this.users = users; this.clock = clock;
    }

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

    /**
     * El feed {@code .ics} del dueño del token en la institución del host, o vacío si el token tiene mala forma (sin tocar la base, R7), no
     * existe en esta institución o su dueño no está ACTIVE (R5): el llamador no distingue el motivo. La consulta corre «como ese usuario»
     * (su principal en el {@link SecurityContextHolder} solo durante ella) en una transacción de solo lectura; el uso se anota después,
     * en su propia transacción. Sin {@code @Transactional} aquí: cada paso abre la suya.
     */
    public Optional<String> render(String token) {
        if (!FeedTokens.wellFormed(token)) return Optional.empty();
        Optional<UUID> tenant = TenantContext.current().filter(t -> !TenantContext.PLATFORM.equals(t));
        if (tenant.isEmpty()) return Optional.empty();
        Optional<UserAccount> owner = store.userByHash(FeedTokens.hash(token)).flatMap(users::findById)
                .filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE);
        if (owner.isEmpty()) return Optional.empty();
        UserAccount user = owner.get();
        Instant now = clock.now();
        List<EventStore.Row> rows = asUser(new AuthenticatedPrincipal(user.id(), tenant.get(), AuthenticatedPrincipal.Kind.USER, user.locale()),
                () -> queries.feedRows(now));
        TenantInfo info = tenants.require();
        String host = info.primaryHostname();
        String timezone = user.timezone() == null || user.timezone().isBlank() ? "UTC" : user.timezone();
        String body = IcsWriter.writeFeed(rows, host, info.name(), timezone, e -> "https://" + host + link(e));
        store.touch(user.id(), now);
        return Optional.of(body);
    }

    /** Ejecuta {@code work} con {@code principal} como usuario autenticado (como lo deja {@code PrincipalJwtConverter}) y restaura el anterior. */
    private static <T> T asUser(AuthenticatedPrincipal principal, Supplier<T> work) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        SecurityContextHolder.setContext(context);
        try {
            return work.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    /** La ficha del evento en la plataforma (la misma que el {@code .ics} de un evento). */
    private static String link(EventStore.Row e) {
        return e.courseId() == null ? "/calendar?evento=" + e.id() : "/courses/" + e.courseId() + "?tab=calendar&evento=" + e.id();
    }
}
