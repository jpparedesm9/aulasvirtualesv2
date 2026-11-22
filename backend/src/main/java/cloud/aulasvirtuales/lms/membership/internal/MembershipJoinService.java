package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.PreparedPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UsernameSuggester;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MembershipJoinService
 *
 * Alta de miembros (spec B §4.2): pública (crea la cuenta PENDING) o con sesión. Solo con la venta abierta (oferta activada y plan
 * Comunidad vigente); límites contados en BD: 200 altas por institución y hora y, en el alta pública, 10 por IP (huella salada) y hora
 * para que una sola IP no agote el cupo de la institución (F1); además del límite por minuto del filtro. Con precio > 0 el plan de
 * PayPal se obtiene ANTES de crear nada (si PayPal falla no queda cuenta); con precio 0 se envía el enlace de confirmación (24 h).
 *
 * Con PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP y §7) el alta de pago crea la fila PENDING {@code PAGOPLUX} sin ninguna llamada
 * remota y devuelve la ruta relativa a {@code /pagar} ({@link #payUrl}); la activa el webhook al liquidar el cobro. El repaso cierra esa
 * PENDING a las 48 h ({@code PAGOPLUX_PENDING_MAX_AGE}) y el alta nunca la cierra antes: solo la retoma {@link #PAGOPLUX_RESUME_MAX_AGE}.
 */
@Service
public class MembershipJoinService {

    static final int JOINS_PER_TENANT_PER_HOUR = 200;
    static final int JOINS_PER_IP_PER_HOUR = 10;
    static final Duration CONFIRM_TTL = Duration.ofHours(24);
    /**
     * Constant: RESUME_MAX_AGE
     *
     * Una PENDING más antigua no se retoma (F3): el repaso la cierra a las 24 h y borra su cuenta, así que un enlace entregado ahora podría
     * cobrar a alguien sin cuenta. Se cierra por la misma vía que el repaso y empieza un alta nueva.
     */
    static final Duration RESUME_MAX_AGE = Duration.ofHours(20);
    /**
     * Constant: PAGOPLUX_RESUME_MAX_AGE
     *
     * Ventana en la que se retoma una PENDING de PagoPlux (misma cuenta y contraseña): dentro de las 24 h en que la cotización anónima
     * acepta la fila ({@link MemberSubscriptionService#PENDING_MAX_AGE}), con una hora de margen para pagar. Pasada, el alta responde 409
     * MEMBERSHIP_EXISTS y NO la cierra: un cobro ya iniciado en el Paybox aún puede liquidarla y solo el repaso la retira a las 48 h.
     */
    static final Duration PAGOPLUX_RESUME_MAX_AGE = Duration.ofHours(23);
    /**
     * Constant: PUBLIC_RETURN_PATH
     *
     * Retorno del alta pública tras {@code /pagar} (la página de retorno consulta el estado con {@code sub}).
     */
    static final String PUBLIC_RETURN_PATH = "/unirse/retorno?sub=";
    /**
     * Constant: PAYPAL_SWITCH_MIN_AGE
     *
     * Edad mínima de una PENDING de PayPal para cambiarla por PagoPlux (Ruling 14): más joven, la pestaña de aprobación de PayPal puede
     * seguir abierta y aprobarla después de cerrarla aquí (cobro del primer ciclo sobre una fila cerrada y una cuenta borrada); se
     * responde el conflicto de «alta en curso» de cada vía.
     */
    static final Duration PAYPAL_SWITCH_MIN_AGE = Duration.ofMinutes(15);
    static final int MAX_PUBLIC_COURSES = 50;

    public record PublicCourse(UUID id, String fullName, String summary) { }
    /**
     * Class: PublicView
     *
     * {@code pagoPluxEnabled}: PagoPlux activo en la plataforma ({@link PagoPluxStatus#enabled()}); {@code paypalConfigured}: PayPal
     * configurado ({@code PayPalGateway.configured()}, el mismo valor que la oferta). Con ambos, la página de alta ofrece solo los medios que hay.
     * {@code pagoPluxTaxIncluded}: el precio cobrado con PagoPlux lleva el IVA incluido ({@link PagoPluxStatus#taxIncluded()}); la página
     * de pago lo anuncia.
     */
    public record PublicView(boolean enabled, int priceCents, String title, String benefits, List<PublicCourse> courses, boolean pagoPluxEnabled,
                             boolean paypalConfigured, boolean pagoPluxTaxIncluded) { }
    /**
     * Class: JoinResult
     *
     * {@code approvalUrl}: enlace de PayPal; {@code payUrl}: ruta relativa a {@code /pagar} de PagoPlux; nulos los dos en un alta gratuita.
     */
    public record JoinResult(UUID subscriptionId, String approvalUrl, boolean confirmationSent, String payUrl) {
        static JoinResult paypal(UUID id, String approvalUrl) { return new JoinResult(id, approvalUrl, false, null); }
        static JoinResult free(UUID id, boolean confirmationSent) { return new JoinResult(id, null, confirmationSent, null); }
        static JoinResult pagoPlux(UUID id, String back) { return new JoinResult(id, null, false, MembershipJoinService.payUrl(id, back)); }
    }
    /**
     * Class: Mine
     *
     * «Mi membresía»: la suscripción que cuenta, su sucesora aprobada (nula si no mantuvo la cancelada) y si puede mantenerla ahora.
     * {@code keepPriceCents} es el precio de la oferta de hoy con el que se mantendría; nulo si no puede.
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
    private final PagoPluxStatus pagoPlux;

    MembershipJoinService(MembershipOfferService offers, MembershipOfferStore offerStore, MemberSubscriptionStore subs, MemberSubscriptionService lifecycle,
                          UserAccounts accounts, AccountConfirmations confirmations, PayPalGateway paypal, Courses courses, TenantLookup tenants,
                          PlatformTransactionManager txManager, PagoPluxStatus pagoPlux) {
        this.pagoPlux = pagoPlux;
        this.offers = offers; this.offerStore = offerStore; this.subs = subs; this.lifecycle = lifecycle; this.accounts = accounts;
        this.confirmations = confirmations; this.paypal = paypal; this.courses = courses; this.tenants = tenants;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: pagoPluxFor
     *
     * ¿Se cobra con PagoPlux? Un medio explícito ({@code PAYPAL}/{@code PAGOPLUX}) siempre se respeta. Sin él: PayPal si está configurado;
     * si no, PagoPlux si está activo (plataforma solo con PagoPlux, Ruling 13); si no, PayPal (y su error de siempre si hace falta).
     */
    public boolean pagoPluxFor(String provider) {
        if (provider != null) return "PAGOPLUX".equals(provider);
        return !paypal.configured() && pagoPlux.enabled();
    }

    /**
     * Function: publicView
     *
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
        return new PublicView(open, o.priceCents(), o.title(), o.benefits(), list, pagoPlux.enabled(), paypal.configured(), pagoPlux.taxIncluded());
    }

    /**
     * Function: joinNew
     *
     * Alta pública: crea la cuenta PENDING y su suscripción PENDING en una transacción (bajo el candado de altas de la institución, que
     * recuenta el tope por hora); con precio 0 envía el enlace de confirmación tras el commit, con precio > 0 crea después, fuera de toda
     * transacción, la suscripción de PayPal. Una institución sin plazas responde como la venta cerrada (no se revelan sus cifras).
     */
    public JoinResult joinNew(UUID tenantId, String displayName, String email, String password, String locale, String clientIp) {
        return joinNew(tenantId, displayName, email, password, locale, clientIp, false);
    }

    /**
     * Function: joinNewPrepaid
     *
     * Alta pública pagada con PagoPlux: como {@link #joinNew(UUID, String, String, String, String, String)} (mismo candado, topes por IP
     * e institución y contraseña preparada fuera de la transacción) pero la fila es PENDING {@code PAGOPLUX}, sin plan ni suscripción
     * de PayPal ni correo, y la respuesta lleva {@code payUrl} con retorno a {@value #PUBLIC_RETURN_PATH} seguido del id. 503
     * PAGOPLUX_NOT_CONFIGURED sin PagoPlux. Con la oferta gratuita, el alta gratuita de siempre (el medio de pago no cuenta).
     */
    public JoinResult joinNewPrepaid(UUID tenantId, String displayName, String email, String password, String locale, String clientIp) {
        return joinNew(tenantId, displayName, email, password, locale, clientIp, true);
    }

    private JoinResult joinNew(UUID tenantId, String displayName, String email, String password, String locale, String clientIp, boolean pagoPluxAsked) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        boolean free = offer.priceCents() == 0;
        boolean prepaid = pagoPluxAsked && !free;
        if (prepaid) requirePagoPlux();
        String mail = email.trim();
        String ipHash = ipHash(tenantId, clientIp);
        Optional<UserAccount> existing = TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail));
        if (existing.isPresent()) {
            Optional<JoinResult> resumed = resume(tenantId, existing.get(), password, prepaid);
            if (resumed.isPresent()) return resumed.get();
            // PENDING vieja cerrada (F3): alta nueva solo si su cuenta se borró (si PayPal la había aprobado, ya es miembro)
            if (TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail)).isPresent()) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        }
        throttle(tenantId, ipHash);   // antes de PayPal: el recuento atómico se repite dentro de la transacción del alta
        MembershipOfferService.PayPalPlan plan = free || prepaid ? null : offers.ensurePayPalPlan(tenantId);
        int price = free ? 0 : prepaid ? offer.priceCents() : plan.priceCents();
        MemberSource source = free ? MemberSource.FREE : prepaid ? MemberSource.PAGOPLUX : MemberSource.PAYPAL;
        // El hash (Argon2, caro a propósito) antes de abrir la transacción del alta: no retiene una conexión del pool mientras se calcula.
        PreparedPassword prepared = TenantContext.runAs(tenantId, () -> accounts.preparePassword(password));
        NewUser newUser = new NewUser(UsernameSuggester.fromEmail(mail), mail, displayName.trim(), null, locale == null ? "es" : locale);
        MemberSub pending;
        try {
            pending = TenantContext.runAs(tenantId, () -> tx.execute(st -> {
                UserAccount u = accounts.createPending(newUser, prepared);   // la plaza, fuera del candado de altas
                subs.lockJoins(tenantId);
                throttle(tenantId, ipHash);
                MemberSub s = MemberSub.pending(tenantId, u.id(), price, source);
                subs.insert(s, true, ipHash);   // esta alta creó la cuenta: su cierre puede borrarla (F4)
                if (free) confirmations.sendConfirmation(u.id(), CONFIRM_TTL);
                return s;
            }));
        } catch (DomainException e) {
            if (e.code() == ErrorCode.CONFLICT) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);   // carrera con otra alta del mismo correo
            if (e.code() == ErrorCode.PLAN_LIMIT_REACHED) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);   // sin plazas: sin cifras al visitante
            throw e;
        }
        if (free) return JoinResult.free(pending.id(), true);
        if (prepaid) return JoinResult.pagoPlux(pending.id(), PUBLIC_RETURN_PATH + pending.id());   // el pago la activa: nada más que crear
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return JoinResult.paypal(pending.id(), created.approveUrl());
    }

    /**
     * Function: resume
     *
     * Correo ya registrado (R8): solo una cuenta PENDING con su alta PENDING abierta y la MISMA contraseña retoma el alta (mismo enlace
     * de PayPal o reenvío del correo); todo lo demás es 409 MEMBERSHIP_EXISTS. Una PENDING de más de {@link #RESUME_MAX_AGE} se cierra
     * con {@code abandonPending} (la vía del repaso: PayPal leído fuera de toda transacción, cierre bajo el bloqueo de la fila y borrado
     * de la cuenta solo si la creó el alta) y devuelve vacío para que el llamador empiece un alta nueva (F3).
     *
     * Una PENDING de PagoPlux nunca se cierra aquí (Ruling 3): un cobro iniciado en el Paybox puede estar en camino y solo el repaso
     * la retira, a las 48 h. Se retoma (mismo {@code payUrl}) mientras tenga menos de {@link #PAGOPLUX_RESUME_MAX_AGE}, pida el alta el
     * medio que pida; más vieja, 409 MEMBERSHIP_EXISTS. Al revés, quien empezó con PayPal y vuelve eligiendo PagoPlux ({@code prepaid})
     * retira la PENDING de PayPal por la misma vía del repaso (si PayPal ya la aprobó, se concilia y la cuenta queda: 409) y empieza de nuevo,
     * pero solo si esa PENDING tiene al menos {@link #PAYPAL_SWITCH_MIN_AGE}; más joven, 409 MEMBERSHIP_EXISTS (Ruling 14).
     */
    private Optional<JoinResult> resume(UUID tenantId, UserAccount u, String password, boolean prepaid) {
        Optional<MemberSub> open = subs.openOf(tenantId, u.id()).filter(s -> s.status() == SubscriptionStatus.PENDING);
        boolean resumable = u.status() == UserAccount.UserStatusView.PENDING && open.isPresent()
                && TenantContext.runAs(tenantId, () -> accounts.verifyPassword(u.id(), password));
        if (!resumable) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        MemberSub s = open.get();
        if (s.source() == MemberSource.PAGOPLUX) {
            if (s.createdAt().isBefore(Instant.now().minus(PAGOPLUX_RESUME_MAX_AGE))) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
            return Optional.of(JoinResult.pagoPlux(s.id(), PUBLIC_RETURN_PATH + s.id()));
        }
        boolean switching = prepaid && s.source() == MemberSource.PAYPAL;
        if (switching && s.createdAt().isAfter(Instant.now().minus(PAYPAL_SWITCH_MIN_AGE))) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        if (s.createdAt().isBefore(Instant.now().minus(RESUME_MAX_AGE)) || switching) {
            lifecycle.abandonPending(s);
            return Optional.empty();
        }
        if (s.source() == MemberSource.FREE) {
            TenantContext.runAs(tenantId, () -> tx.executeWithoutResult(st -> confirmations.sendConfirmation(u.id(), CONFIRM_TTL)));
            return Optional.of(JoinResult.free(s.id(), true));
        }
        String approval = pendingApproval(s);
        if (approval == null) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        return Optional.of(JoinResult.paypal(s.id(), approval));
    }

    /**
     * Function: joinSignedIn
     *
     * Alta de una persona con sesión (sin crear cuenta). Con una PENDING de PayPal sin aprobar devuelve su enlace; con otra abierta, 409.
     */
    public JoinResult joinSignedIn(UUID tenantId, UUID userId) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        Optional<MemberSub> open = subs.openOf(tenantId, userId);
        if (open.isPresent()) {
            String approval = open.get().status() == SubscriptionStatus.PENDING ? pendingApproval(open.get()) : null;
            if (approval == null) throw new DomainException(ErrorCode.BILLING_STATE);
            return JoinResult.paypal(open.get().id(), approval);
        }
        throttle(tenantId);
        if (offer.priceCents() == 0) return JoinResult.free(lifecycle.grantFree(tenantId, userId).id(), false);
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
        return JoinResult.paypal(pending.id(), created.approveUrl());
    }

    /**
     * Function: joinSignedInPrepaid
     *
     * Alta con sesión pagada con PagoPlux: la PENDING {@code PAGOPLUX} del usuario (la suya si ya la tiene; si tenía una PENDING de PayPal
     * sin aprobar y de al menos {@link #PAYPAL_SWITCH_MIN_AGE}, se retira como un checkout abandonado; más joven, 409 BILLING_STATE) con
     * {@code payUrl} de vuelta a {@value MemberSubscriptionService#KEEP_RETURN_PATH}.
     * Otra abierta, 409 BILLING_STATE (como el alta de PayPal). Oferta gratuita: el alta gratuita de siempre. 503 sin PagoPlux.
     */
    public JoinResult joinSignedInPrepaid(UUID tenantId, UUID userId) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        if (offer.priceCents() == 0) return joinSignedIn(tenantId, userId);
        requirePagoPlux();
        Optional<MemberSub> open = subs.openOf(tenantId, userId);
        if (open.isPresent() && open.get().status() == SubscriptionStatus.PENDING && open.get().succeedsId() == null) {
            MemberSub s = open.get();
            if (s.source() == MemberSource.PAGOPLUX) return JoinResult.pagoPlux(s.id(), MemberSubscriptionService.KEEP_RETURN_PATH);
            boolean young = s.createdAt().isAfter(Instant.now().minus(PAYPAL_SWITCH_MIN_AGE));
            if (s.source() == MemberSource.PAYPAL && young) throw new DomainException(ErrorCode.BILLING_STATE);   // Ruling 14: alta de PayPal en curso
            if (s.source() == MemberSource.PAYPAL && !lifecycle.abandonPending(s).status().open()) open = subs.openOf(tenantId, userId);
        }
        if (open.isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);
        throttle(tenantId);
        MemberSub pending = MemberSub.pending(tenantId, userId, offer.priceCents(), MemberSource.PAGOPLUX);
        try {
            tx.executeWithoutResult(st -> {
                subs.lockJoins(tenantId);
                throttle(tenantId);
                subs.insert(pending);   // la cuenta ya existía: cerrar esta PENDING nunca la borra
            });
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);   // otra pestaña la creó a la vez
        }
        return JoinResult.pagoPlux(pending.id(), MemberSubscriptionService.KEEP_RETURN_PATH);
    }

    /**
     * Function: renew
     *
     * «Renovar» en «Mi membresía» (prepago con PagoPlux): exige PagoPlux (503) y la venta abierta y de pago (409 MEMBERSHIP_CLOSED); la
     * fila la elige {@link MemberSubscriptionService#renewPrepaid}. El {@code payUrl} vuelve a «Mi membresía».
     */
    public JoinResult renew(UUID tenantId, UUID userId) {
        requirePagoPlux();
        if (offers.requireOpen(tenantId).priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        return JoinResult.pagoPlux(lifecycle.renewPrepaid(tenantId, userId), MemberSubscriptionService.KEEP_RETURN_PATH);
    }

    /**
     * Function: afterReturn
     *
     * Retorno tras pagar: el estado de la suscripción de ESTA institución (404 si es de otra). Una de PayPal se concilia antes (idempotente);
     * una de PagoPlux se devuelve tal cual, sin llamada remota: la activa el webhook y la página de retorno vuelve a consultar.
     */
    public SubscriptionStatus afterReturn(UUID tenantId, UUID subscriptionId) { return afterReturnRow(tenantId, subscriptionId).status(); }

    /**
     * Function: afterReturnRow
     *
     * Como {@link #afterReturn}, la fila entera (el retorno público expone además su fuente). Mismo 404 para una inexistente o de otra institución.
     */
    public MemberSub afterReturnRow(UUID tenantId, UUID subscriptionId) {
        MemberSub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (s.source() == MemberSource.PAGOPLUX) return s;
        return lifecycle.reconcile(s);
    }

    /**
     * Function: confirm
     *
     * Confirmación del correo de un alta gratuita. El enlace solo vale para una cuenta PENDING (lo comprueba {@code consumeConfirmation})
     * con una suscripción PENDING FREE abierta (lo comprueba {@code confirmFree}); cualquier otro caso es 401 y deshace el consumo.
     */
    public MemberSub confirm(UUID tenantId, String token) {
        return lifecycle.confirmFree(tenantId, () -> confirmations.consumeConfirmation(token));
    }

    /**
     * Function: mine
     *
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
        // prepago con lo pagado ya terminado: el acceso acabó (inForce) aunque el repaso aún no la venció; se muestra vencida para «Renovar»
        MemberSub shown = lapsedPrepaid(current.get(), now)
                ? current.get().with(SubscriptionStatus.EXPIRED, current.get().currentPeriodStart(), current.get().currentPeriodEnd(), current.get().cancelAtPeriodEnd())
                : current.get();
        return Optional.of(new Mine(shown, successor, keep, keep ? offer.priceCents() : null));
    }

    /**
     * Function: keep
     *
     * «Mantener mi suscripción» (spec §4.3): crea la sucesora de la cancelada vigente (PENDING, {@code succeeds_id}, precio de la oferta
     * de hoy, sin crear cuenta ni consumir cupo) y su suscripción de PayPal con el primer cobro el día en que termina lo ya pagado;
     * devuelve el enlace de aprobación. Una sucesora PENDING anterior se retira antes (como un checkout abandonado). 409 BILLING_STATE
     * si no hay una cancelada con periodo por delante, ya hay una que se renueva, o la oferta está cerrada o es gratuita.
     *
     * Una sola sucesora: se inserta bajo el bloqueo de la cancelada, que se vuelve a comprobar ahí junto con que no tenga ya otra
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
        return (MemberSubscriptionService.cancelRequested(s) || lapsedPrepaid(s, now)) && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now);
    }

    /** ¿Prepago de PagoPlux ACTIVE cuyo periodo pagado ya terminó? (sin gracia: lo pagado acaba ahí; el repaso la vencerá). */
    private static boolean lapsedPrepaid(MemberSub s, Instant now) {
        return s.source() == MemberSource.PAGOPLUX && s.status() == SubscriptionStatus.ACTIVE && s.currentPeriodEnd() != null
                && !s.currentPeriodEnd().isAfter(now);
    }

    /** 503 PAGOPLUX_NOT_CONFIGURED si PagoPlux no está activo en la plataforma. */
    private void requirePagoPlux() {
        if (!pagoPlux.enabled()) throw new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
    }

    /**
     * Function: payUrl
     *
     * Ruta relativa de pago con PagoPlux: {@code /pagar?purpose=MEMBERSHIP&ref=} más el id de la suscripción y {@code &return=} más la ruta de retorno codificada. Relativa a propósito: el
     * frontend solo acepta rutas internas permitidas en {@code return}.
     */
    static String payUrl(UUID subscriptionId, String back) {
        return "/pagar?purpose=MEMBERSHIP&ref=" + subscriptionId + "&return=" + URLEncoder.encode(back, StandardCharsets.UTF_8);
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

    /**
     * Function: ipHash
     *
     * Huella salada de la IP del cliente: SHA-256 (hex) de {@code tenantId + ':' + ip}. La IP en claro nunca se guarda.
     */
    static String ipHash(UUID tenantId, String clientIp) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((tenantId + ":" + (clientIp == null ? "" : clientIp)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String hostname(UUID tenantId) { return tenants.byId(tenantId).orElseThrow().primaryHostname(); }
}
