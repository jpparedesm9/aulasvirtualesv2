package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Alta de miembros (spec B §4.2): pública (crea la cuenta PENDING) o con sesión. Solo con la venta abierta (oferta activada y plan
 * Comunidad vigente); límites contados en BD: 200 altas por institución y hora y, en el alta pública, 10 por IP (huella salada) y hora
 * para que una sola IP no agote el cupo de la institución (F1); además del límite por minuto del filtro. Con precio > 0 el plan de
 * PayPal se obtiene ANTES de crear nada (si PayPal falla no queda cuenta); con precio 0 se envía el enlace de confirmación (24 h).
 */
@Service
public class MembershipJoinService {

    static final int JOINS_PER_TENANT_PER_HOUR = 200;
    static final int JOINS_PER_IP_PER_HOUR = 10;
    static final Duration CONFIRM_TTL = Duration.ofHours(24);
    /**
     * Una PENDING más antigua no se retoma (F3): el repaso la cierra a las 24 h y borra su cuenta, así que un enlace entregado ahora podría
     * cobrar a alguien sin cuenta. Se cierra por la misma vía que el repaso y empieza un alta nueva.
     */
    static final Duration RESUME_MAX_AGE = Duration.ofHours(20);
    static final int MAX_PUBLIC_COURSES = 50;

    public record PublicCourse(UUID id, String fullName, String summary) { }
    public record PublicView(boolean enabled, int priceCents, String title, String benefits, List<PublicCourse> courses) { }
    public record JoinResult(UUID subscriptionId, String approvalUrl, boolean confirmationSent) { }
    /**
     * «Mi membresía»: la suscripción que cuenta, su sucesora aprobada (nula si no mantuvo la cancelada) y si puede mantenerla ahora.
     *
     * @param keepPriceCents precio de la oferta de hoy con el que se mantendría; nulo si no puede
     */
    public record Mine(MemberSub current, MemberSub successor, boolean keepAvailable, Integer keepPriceCents) { }

    private final MembershipOfferService offers;
    private final MembershipOfferStore offerStore;
    private final MemberSubscriptionStore subs;
    private final MemberSubscriptionService lifecycle;
    private final UserAccounts accounts;
    private final AccountConfirmations confirmations;
    private final PayPalGateway paypal;
    private final Courses courses;
    private final TenantLookup tenants;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    MembershipJoinService(MembershipOfferService offers, MembershipOfferStore offerStore, MemberSubscriptionStore subs, MemberSubscriptionService lifecycle,
                          UserAccounts accounts, AccountConfirmations confirmations, PayPalGateway paypal, Courses courses, TenantLookup tenants,
                          PlatformTransactionManager txManager) {
        this.offers = offers; this.offerStore = offerStore; this.subs = subs; this.lifecycle = lifecycle; this.accounts = accounts;
        this.confirmations = confirmations; this.paypal = paypal; this.courses = courses; this.tenants = tenants;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Lo que ve el visitante: con la venta cerrada solo {@code enabled=false} (sin cursos). Institución del contexto. Los cursos de un periodo
     * cerrado no se anuncian: la sincronización de membresía no matricula en ellos a un miembro nuevo.
     */
    public PublicView publicView(UUID tenantId, boolean withCourses) {
        MembershipOfferStore.Offer o = offerStore.get(tenantId);
        boolean open = offers.open(tenantId);
        List<PublicCourse> list = open && withCourses
                ? courses.visibleCourses().stream().filter(c -> !c.readOnly()).limit(MAX_PUBLIC_COURSES)
                        .map(c -> new PublicCourse(c.id(), c.fullName(), c.summary())).toList()
                : List.of();
        return new PublicView(open, o.priceCents(), o.title(), o.benefits(), list);
    }

    /**
     * Alta pública: crea la cuenta PENDING y su suscripción PENDING en una transacción (bajo el candado de altas de la institución, que
     * recuenta el tope por hora); con precio 0 envía el enlace de confirmación tras el commit, con precio > 0 crea después, fuera de toda
     * transacción, la suscripción de PayPal. Una institución sin plazas responde como la venta cerrada (no se revelan sus cifras).
     */
    public JoinResult joinNew(UUID tenantId, String displayName, String email, String password, String locale, String clientIp) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        String mail = email.trim();
        String ipHash = ipHash(tenantId, clientIp);
        Optional<UserAccount> existing = TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail));
        if (existing.isPresent()) {
            Optional<JoinResult> resumed = resume(tenantId, existing.get(), password);
            if (resumed.isPresent()) return resumed.get();
            // PENDING vieja cerrada (F3): alta nueva solo si su cuenta se borró (si PayPal la había aprobado, ya es miembro)
            if (TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail)).isPresent()) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        }
        throttle(tenantId, ipHash);   // antes de PayPal: el recuento atómico se repite dentro de la transacción del alta
        boolean free = offer.priceCents() == 0;
        MembershipOfferService.PayPalPlan plan = free ? null : offers.ensurePayPalPlan(tenantId);
        int price = free ? 0 : plan.priceCents();
        NewUser newUser = new NewUser(username(mail), mail, displayName.trim(), password, locale == null ? "es" : locale);
        MemberSub pending;
        try {
            pending = TenantContext.runAs(tenantId, () -> tx.execute(st -> {
                UserAccount u = accounts.createPending(newUser);   // hash y plaza fuera del candado de altas (no se retiene durante el hash)
                subs.lockJoins(tenantId);
                throttle(tenantId, ipHash);
                MemberSub s = MemberSub.pending(tenantId, u.id(), price, free ? MemberSource.FREE : MemberSource.PAYPAL);
                subs.insert(s, true, ipHash);   // esta alta creó la cuenta: su cierre puede borrarla (F4)
                if (free) confirmations.sendConfirmation(u.id(), CONFIRM_TTL);
                return s;
            }));
        } catch (DomainException e) {
            if (e.code() == ErrorCode.CONFLICT) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);   // carrera con otra alta del mismo correo
            if (e.code() == ErrorCode.PLAN_LIMIT_REACHED) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);   // sin plazas: sin cifras al visitante
            throw e;
        }
        if (free) return new JoinResult(pending.id(), null, true);
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return new JoinResult(pending.id(), created.approveUrl(), false);
    }

    /**
     * Correo ya registrado (R8): solo una cuenta PENDING con su alta PENDING abierta y la MISMA contraseña retoma el alta (mismo enlace
     * de PayPal o reenvío del correo); todo lo demás es 409 MEMBERSHIP_EXISTS. Una PENDING de más de {@link #RESUME_MAX_AGE} se cierra
     * con {@code abandonPending} (la vía del repaso: PayPal leído fuera de toda transacción, cierre bajo el bloqueo de la fila y borrado
     * de la cuenta solo si la creó el alta) y devuelve vacío para que el llamador empiece un alta nueva (F3).
     */
    private Optional<JoinResult> resume(UUID tenantId, UserAccount u, String password) {
        Optional<MemberSub> open = subs.openOf(tenantId, u.id()).filter(s -> s.status() == SubscriptionStatus.PENDING);
        boolean resumable = u.status() == UserAccount.UserStatusView.PENDING && open.isPresent()
                && TenantContext.runAs(tenantId, () -> accounts.verifyPassword(u.id(), password));
        if (!resumable) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        MemberSub s = open.get();
        if (s.createdAt().isBefore(Instant.now().minus(RESUME_MAX_AGE))) {
            lifecycle.abandonPending(s);
            return Optional.empty();
        }
        if (s.source() == MemberSource.FREE) {
            TenantContext.runAs(tenantId, () -> tx.executeWithoutResult(st -> confirmations.sendConfirmation(u.id(), CONFIRM_TTL)));
            return Optional.of(new JoinResult(s.id(), null, true));
        }
        String approval = pendingApproval(s);
        if (approval == null) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        return Optional.of(new JoinResult(s.id(), approval, false));
    }

    /** Alta de una persona con sesión (sin crear cuenta). Con una PENDING de PayPal sin aprobar devuelve su enlace; con otra abierta, 409. */
    public JoinResult joinSignedIn(UUID tenantId, UUID userId) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        Optional<MemberSub> open = subs.openOf(tenantId, userId);
        if (open.isPresent()) {
            String approval = open.get().status() == SubscriptionStatus.PENDING ? pendingApproval(open.get()) : null;
            if (approval == null) throw new DomainException(ErrorCode.BILLING_STATE);
            return new JoinResult(open.get().id(), approval, false);
        }
        throttle(tenantId);
        if (offer.priceCents() == 0) return new JoinResult(lifecycle.grantFree(tenantId, userId).id(), null, false);
        MembershipOfferService.PayPalPlan plan = offers.ensurePayPalPlan(tenantId);
        MemberSub pending = MemberSub.pending(tenantId, userId, plan.priceCents(), MemberSource.PAYPAL);
        try {
            tx.executeWithoutResult(st -> {
                subs.lockJoins(tenantId);
                throttle(tenantId);
                subs.insert(pending);
            });
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);   // otra pestaña la creó a la vez
        }
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return new JoinResult(pending.id(), created.approveUrl(), false);
    }

    /** Retorno de PayPal: concilia la suscripción de ESTA institución (404 si es de otra) y devuelve su estado. Idempotente. */
    public SubscriptionStatus afterReturn(UUID tenantId, UUID subscriptionId) {
        MemberSub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return lifecycle.reconcile(s).status();
    }

    /**
     * Confirmación del correo de un alta gratuita. El enlace solo vale para una cuenta PENDING (lo comprueba {@code consumeConfirmation})
     * con una suscripción PENDING FREE abierta (lo comprueba {@code confirmFree}); cualquier otro caso es 401 y deshace el consumo.
     */
    public SubscriptionStatus confirm(UUID tenantId, String token) {
        return lifecycle.confirmFree(tenantId, () -> confirmations.consumeConfirmation(token)).status();
    }

    /**
     * «Mi membresía»: la suscripción que hoy cuenta (la abierta más antigua que no haya terminado; si no, la abierta más antigua; sin
     * abiertas, la más reciente, vencida o no), su sucesora aprobada si mantuvo la cancelada, y si puede mantenerla ahora (con el precio
     * de la oferta de hoy, nulo si no puede).
     */
    public Optional<Mine> mine(UUID tenantId, UUID userId) {
        List<MemberSub> open = subs.openAllOf(tenantId, userId);
        Instant now = Instant.now();
        Optional<MemberSub> current = open.stream().filter(s -> !ended(s, now)).findFirst().or(() -> open.stream().findFirst())
                .or(() -> subs.latestOf(tenantId, userId));
        if (current.isEmpty()) return Optional.empty();
        MembershipOfferStore.Offer offer = offerStore.get(tenantId);
        boolean keep = keepOffered(tenantId, offer) && MemberSubscriptionService.keepable(open, now).isPresent();
        MemberSub successor = lifecycle.approvedSuccessorOf(current.get()).orElse(null);
        return Optional.of(new Mine(current.get(), successor, keep, keep ? offer.priceCents() : null));
    }

    /**
     * «Mantener mi suscripción» (spec §4.3): crea la sucesora de la cancelada vigente (PENDING, {@code succeeds_id}, precio de la oferta
     * de hoy, sin crear cuenta ni consumir cupo) y su suscripción de PayPal con el primer cobro el día en que termina lo ya pagado;
     * devuelve el enlace de aprobación. Una sucesora PENDING anterior se retira antes (como un checkout abandonado). 409 BILLING_STATE
     * si no hay una cancelada con periodo por delante, ya hay una que se renueva, o la oferta está cerrada o es gratuita.
     *
     * <p>Una sola sucesora: se inserta bajo el bloqueo de la cancelada, que se vuelve a comprobar ahí junto con que no tenga ya otra
     * abierta (el índice único admite varias marcadas, no lo garantiza él). PayPal, fuera de toda transacción y después.
     */
    public String keep(UUID tenantId, UUID userId) {
        if (!keepOffered(tenantId, offerStore.get(tenantId))) throw new DomainException(ErrorCode.BILLING_STATE);
        if (MemberSubscriptionService.keepable(subs.openAllOf(tenantId, userId), Instant.now()).isEmpty()) throw new DomainException(ErrorCode.BILLING_STATE);
        for (MemberSub o : subs.openAllOf(tenantId, userId)) {
            if (o.succeedsId() != null && o.status() == SubscriptionStatus.PENDING) lifecycle.abandonPending(o);
        }
        MemberSub candidate = MemberSubscriptionService.keepable(subs.openAllOf(tenantId, userId), Instant.now())
                .orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));   // la retirada ya estaba aprobada: ya se renueva
        throttle(tenantId);
        MembershipOfferService.PayPalPlan plan = offers.ensurePayPalPlan(tenantId);
        MemberSub successor = MemberSub.pending(tenantId, userId, plan.priceCents(), MemberSource.PAYPAL).succeeding(candidate.id());
        MemberSub cancelled;
        try {
            cancelled = TenantContext.runAs(tenantId, () -> tx.execute(st -> {
                subs.lockJoins(tenantId);   // antes del bloqueo de la fila (nunca al revés)
                throttle(tenantId);
                subs.lock(candidate.id());
                MemberSub fresh = MemberSubscriptionService.keepable(subs.openAllOf(tenantId, userId), Instant.now())
                        .filter(c -> c.id().equals(candidate.id())).orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));
                if (subs.successorOf(fresh.id()).isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);   // otra pestaña la creó
                subs.insert(successor, false);   // la cuenta ya existía: cerrar la sucesora nunca la borra
                return fresh;
            }));
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);
        }
        return lifecycle.attachSuccessor(successor, plan.id(), cancelled.currentPeriodEnd(), hostname(tenantId)).approveUrl();
    }

    /** ¿Ofrece hoy la institución algo que mantener? Venta abierta y de pago. */
    private boolean keepOffered(UUID tenantId, MembershipOfferStore.Offer offer) { return offer.priceCents() > 0 && offers.open(tenantId); }

    /** ¿Terminó ya? (con la baja pedida y el periodo pasado: el repaso aún no la venció). */
    private static boolean ended(MemberSub s, Instant now) {
        return MemberSubscriptionService.cancelRequested(s) && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now);
    }

    /** Enlace de aprobación de una PENDING de PayPal que sigue sin aprobar, o {@code null}. */
    private String pendingApproval(MemberSub s) {
        if (s.source() != MemberSource.PAYPAL || s.paypalSubscriptionId() == null) return null;
        PayPalGateway.RemoteSubscription r = paypal.getSubscription(s.paypalSubscriptionId());
        return PayPalStatus.of(r.status()) == PayPalStatus.APPROVAL_PENDING ? r.approveUrl() : null;
    }

    /** Tope por institución (todas las altas, con sesión incluidas). */
    private void throttle(UUID tenantId) {
        if (subs.createdLastHour(tenantId) >= JOINS_PER_TENANT_PER_HOUR) throw rateLimited();
    }

    /** Alta pública: tope por IP (por su huella) y después el de la institución. */
    private void throttle(UUID tenantId, String ipHash) {
        if (subs.createdLastHourFromIp(tenantId, ipHash) >= JOINS_PER_IP_PER_HOUR) throw rateLimited();
        throttle(tenantId);
    }

    private static DomainException rateLimited() {
        return new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", 3600);
    }

    /** Huella salada de la IP del cliente: SHA-256 (hex) de {@code tenantId + ':' + ip}. La IP en claro nunca se guarda. */
    static String ipHash(UUID tenantId, String clientIp) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((tenantId + ":" + (clientIp == null ? "" : clientIp)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String hostname(UUID tenantId) { return tenants.byId(tenantId).orElseThrow().primaryHostname(); }

    /** Usuario derivado del correo ({@code [a-z0-9._-]}, 3–40) más un sufijo aleatorio: nunca choca en la práctica y no revela nada. */
    String username(String email) {
        int at = email.indexOf('@');
        String local = (at > 0 ? email.substring(0, at) : email).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "");
        if (local.length() < 3) local = "socio";
        if (local.length() > 40) local = local.substring(0, 40);
        byte[] b = new byte[3];
        random.nextBytes(b);
        return local + "-" + HexFormat.of().formatHex(b);
    }
}
