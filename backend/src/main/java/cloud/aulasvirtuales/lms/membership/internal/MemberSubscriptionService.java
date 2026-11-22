package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SaleRecovery;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.MembershipChanged;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MemberSubscriptionService
 *
 * Ciclo de vida de la suscripción del miembro (spec B §4.3), con las reglas de A: PayPal se lee o se llama SIEMPRE fuera de la
 * transacción; cada escritura relee la fila bajo su bloqueo ({@code membership:sub:} más el id de la fila) dentro de una transacción corta abierta
 * bajo la institución de la fila (toca {@code app_user} con RLS); los avisos y {@link MembershipChanged} salen tras el commit. Una
 * PENDING sin aprobar se cierra en local sin pedir la baja (PayPal solo cancela ACTIVE/SUSPENDED). Una baja se registra primero
 * (marcada y con su origen y motivo) y después se pide a PayPal; si PayPal no la confirma queda pendiente y el tic rápido de billing
 * la reintenta ({@link #retryPendingCancels}). Las prepago de PagoPlux ({@link MemberSource#PAGOPLUX}) no pasan por PayPal en ningún
 * paso: el repaso las vence al fin de lo pagado, avisa 7 días antes (con invitación a renovar si no la canceló) y su baja marca la fila sin cortar el acceso ya pagado.
 */
@Service
public class MemberSubscriptionService implements Memberships {

    private static final Logger log = LoggerFactory.getLogger(MemberSubscriptionService.class);
    static final Duration PENDING_MAX_AGE = Duration.ofHours(24);
    /**
     * Constant: PAGOPLUX_PENDING_MAX_AGE
     *
     * Edad a la que el repaso abandona una PENDING de PagoPlux (Ruling 11). Más que las {@link #PENDING_MAX_AGE} de PayPal: una cotización
     * anónima vale 24 h ({@link #PENDING_MAX_AGE}, que sigue fijando {@link MembershipPagoPluxPurpose}), el pedido iniciado al final de esa
     * ventana caduca 2 h después y la liquidación aún puede tardar tras el cobro. Cerrar antes la fila (y borrar la cuenta que creó el alta)
     * dejaría un cobro sin fila a la que aplicarse.
     */
    static final Duration PAGOPLUX_PENDING_MAX_AGE = Duration.ofHours(48);
    static final Duration EXPIRING_LEAD = Duration.ofDays(3);
    /**
     * Constant: PREPAID_EXPIRING_LEAD
     *
     * Antelación del aviso «termina el…» de una prepago de PagoPlux (una sola vez; PayPal conserva {@link #EXPIRING_LEAD}, solo para las
     * marcadas). Sin baja pedida es el recordatorio de renovación ({@link MembershipNotificationTypes#PREPAID_EXPIRING}); con ella, el
     * mismo aviso que PayPal da a las canceladas ({@link MembershipNotificationTypes#EXPIRING}).
     */
    static final Duration PREPAID_EXPIRING_LEAD = Duration.ofDays(7);
    static final int MAX_PER_TICK = 200;
    /**
     * Constant: MAX_CANCEL_RETRIES_PER_TICK
     *
     * Bajas pendientes de confirmar en PayPal que se reintentan por pasada del tic rápido.
     */
    static final int MAX_CANCEL_RETRIES_PER_TICK = 500;
    /**
     * Constant: RENEWAL_WINDOW
     *
     * Un cobro legítimo con la baja pedida es la renovación si se cobró a partir de esta antelación respecto del fin del periodo.
     */
    static final Duration RENEWAL_WINDOW = Duration.ofDays(15);
    /**
     * Constant: MAX_CONSECUTIVE_PAYPAL_FAILURES
     *
     * Fallos seguidos de PayPal tras los que se detiene una pasada del tic rápido (con PayPal caído, 500 filas × 15 s serían horas).
     */
    static final int MAX_CONSECUTIVE_PAYPAL_FAILURES = 5;
    /**
     * Constant: KEEP_RETURN_PATH
     *
     * Página del miembro a la que PayPal devuelve tras aprobar (o abandonar) una sucesora de «mantener».
     */
    static final String KEEP_RETURN_PATH = "/profile/membership";
    /**
     * Constant: KEEP_MIN_LEFT
     *
     * Lo mínimo que debe quedarle a la cancelada para mantenerla: PayPal solo acepta un inicio futuro y la aprobación lleva unos minutos
     * (con el inicio ya pasado PayPal cobraría al aprobar, encima de días ya pagados).
     */
    static final Duration KEEP_MIN_LEFT = Duration.ofMinutes(10);
    /** Filas por pasada del barrido; solo las pruebas lo cambian (sin otro contexto de Spring). */
    private volatile int sweepLimit = MAX_PER_TICK;
    /** Notas que se guardan junto al evento de PayPal cuando un cobro no se puede asentar (P5). */
    static final String TENANT_MISMATCH = "institución del pago y de la membresía no coinciden: no se asienta";
    static final String SALE_OF_ANOTHER = "venta ya registrada para otra suscripción: no se asienta";
    static final String NOTHING_TO_REFUND = "sin importe por reembolsar: no se asienta";
    /** Nota del evento de un cobro tardío (spec §4.1.3). */
    static final String LATE_CHARGE = "cobro tardío: se reembolsa entero";
    /** Nota del evento de un cobro huérfano (R1): una venta sobre una fila cerrada que nunca tuvo periodo ni baja; se trata como tardío. */
    static final String ORPHAN_CHARGE = "cobro huérfano (membresía cerrada sin periodo): se reembolsa entero";
    /** Motivo de la baja en PayPal de una suscripción que cobra pero cuya fila local no está vigente (la retira la conciliación o el cobro huérfano). */
    private static final String NOT_IN_FORCE = "Membresía no vigente";

    /** Resultado de una escritura: la fila resultante y el aviso (si procede) que se emite después del commit. */
    private record Outcome(MemberSub sub, Runnable notice) { }

    /** Primer paso de una baja: la escritura y si registró la petición ({@code false}: ya estaba pedida, cerrada o no procede). */
    private record Requested(Outcome outcome, boolean written) { }

    private final MemberSubscriptionStore subs;
    private final PayPalGateway paypal;
    private final SaleRecovery sales;
    private final BillingTerms terms;
    private final MembershipPayments payments;
    private final LedgerService ledger;
    private final UserAccounts accounts;
    private final MembershipNotifier notifier;
    private final ApplicationEventPublisher events;
    private final TenantLookup tenants;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;
    private final MembershipOfferStore offers;

    MemberSubscriptionService(MemberSubscriptionStore subs, PayPalGateway paypal, BillingTerms terms, MembershipPayments payments, LedgerService ledger,
                              UserAccounts accounts, MembershipNotifier notifier, ApplicationEventPublisher events, TenantLookup tenants,
                              PlatformTransactionManager txManager, SaleRecovery sales, MembershipOfferStore offers) {
        this.sales = sales;
        this.offers = offers;
        this.subs = subs; this.paypal = paypal; this.terms = terms; this.payments = payments; this.ledger = ledger;
        this.accounts = accounts; this.notifier = notifier; this.events = events; this.tenants = tenants;
        this.tx = new TransactionTemplate(txManager);
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ Memberships

    /** Vigente si ALGUNA de sus abiertas está en vigor (la cancelada hasta su fin y, con «mantener», su sucesora desde su aprobación). */
    @Override
    public boolean isActiveMember(UUID tenantId, UUID userId) {
        Instant now = Instant.now();
        Duration grace = grace();
        return subs.openAllOf(tenantId, userId).stream().anyMatch(s -> inForce(s, now, grace));
    }

    @Override
    public List<UUID> activeMemberIds(UUID tenantId) {
        Instant now = Instant.now();
        Duration grace = grace();
        return subs.activeOrPastDue(tenantId).stream().filter(s -> inForce(s, now, grace)).map(MemberSub::userId).distinct().toList();
    }

    /**
     * Function: inForce
     *
     * Vigencia con tope duro aunque el repaso se retrase (aprendizaje de A): FREE/MANUAL ACTIVE sin fin o hasta su fin; PAYPAL ACTIVE
     * hasta el fin más la gracia (sin baja) o hasta el fin (con baja pedida, confirmada o no); PAST_DUE hasta el fin más la gracia, o
     * hasta el fin si tiene la baja pedida (tras la baja no hay gracia). Una sucesora de «mantener» que aún no empezó
     * ({@link #notStarted}) no está en vigor: hasta su inicio la cubre la cancelada, y así una baja pendiente en PayPal de la sucesora
     * nunca da acceso cuando la cancelada ya terminó (p. ej. por un reembolso). Desde su inicio, la regla de siempre.
     */
    static boolean inForce(MemberSub s, Instant now, Duration grace) {
        Instant end = s.currentPeriodEnd();
        return switch (s.status()) {
            case ACTIVE -> {
                if (notStarted(s, now)) yield false;   // sucesora sin empezar: hasta su inicio la cubre la cancelada
                if (end == null) yield true;
                boolean renewable = s.source() == MemberSource.PAYPAL && !cancelRequested(s);
                yield !now.isAfter(renewable ? end.plus(grace) : end);
            }
            case PAST_DUE -> end != null && !now.isAfter(cancelRequested(s) ? end : end.plus(grace));
            case PENDING, CANCELLED, EXPIRED -> false;
        };
    }

    /** ¿Tiene la baja pedida? También las marcadas antes de registrar la baja (sin datos de la baja: origen desconocido). */
    static boolean cancelRequested(MemberSub s) { return s.cancelAtPeriodEnd() || s.cancellation() != null; }

    // ------------------------------------------------------------------ alta

    /**
     * Function: attachPayPal
     *
     * Crea en PayPal la suscripción de una fila PENDING ya confirmada en BD ({@code custom_id} = id de la fila, solo informativo: el
     * enrutado es por el id de PayPal). Si PayPal falla, la fila se cierra y la cuenta PENDING (si lo es) se borra antes de relanzar.
     * Si la escritura del id fallara después, la suscripción queda APPROVAL_PENDING sin enlace entregado: no puede cobrar.
     */
    public PayPalGateway.RemoteSubscription attachPayPal(MemberSub pending, String planId, String hostname) {
        String base = "https://" + hostname + "/unirse";
        return attachPayPal(pending, planId, null, base + "/retorno?sub=" + pending.id(), base + "?cancelado=1");
    }

    /**
     * Function: attachSuccessor
     *
     * «Mantener mi suscripción» (spec §4.3): como {@link #attachPayPal(MemberSub, String, String)} para una sucesora, con el primer cobro
     * en {@code startTime} (el fin de lo ya pagado). La persona tiene sesión: PayPal la devuelve a «Mi membresía» con el id de la
     * sucesora ({@value #KEEP_RETURN_PATH}{@code ?sub=} más el id), que la página concilia con el retorno público de siempre.
     */
    public PayPalGateway.RemoteSubscription attachSuccessor(MemberSub successor, String planId, Instant startTime, String hostname) {
        String base = "https://" + hostname + KEEP_RETURN_PATH;
        return attachPayPal(successor, planId, startTime, base + "?sub=" + successor.id(), base + "?cancelado=1");
    }

    private PayPalGateway.RemoteSubscription attachPayPal(MemberSub pending, String planId, Instant startTime, String returnUrl, String cancelUrl) {
        PayPalGateway.RemoteSubscription created;
        try {
            created = paypal.createSubscription(planId, pending.id().toString(), startTime, returnUrl, cancelUrl);
            if (created == null || created.id() == null || created.id().isBlank() || created.approveUrl() == null) {
                log.warn("PayPal creó la suscripción de la membresía {} sin id o sin enlace de aprobación", pending.id());
                throw new DomainException(ErrorCode.PAYPAL_ERROR);
            }
        } catch (RuntimeException e) {
            try {
                emit(write(pending.tenantId(), () -> {
                    MemberSub fresh = locked(pending);
                    return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
                }));
            } catch (RuntimeException cleanup) {   // el repaso la cerrará a las 24 h; se relanza el fallo original de PayPal
                log.warn("No se pudo cerrar la membresía {} tras fallar PayPal ({})", pending.id(), cleanup.getClass().getSimpleName());
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        write(pending.tenantId(), () -> {
            subs.lock(pending.id());
            subs.attachPayPal(pending.id(), created.id(), planId);
            return null;
        });
        return created;
    }

    /**
     * Function: grantFree
     *
     * Persona con sesión que se une a una membresía de precio 0: ACTIVE al instante (R15). 409 BILLING_STATE si ya tiene una abierta.
     */
    public MemberSub grantFree(UUID tenantId, UUID userId) {
        return emit(write(tenantId, () -> {
            Instant now = Instant.now();
            MemberSub s = new MemberSub(UUID.randomUUID(), tenantId, userId, 0, SubscriptionStatus.ACTIVE, MemberSource.FREE, null, null, now, null, false,
                    null, now, now);
            try {
                subs.insert(s);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new DomainException(ErrorCode.BILLING_STATE);
            }
            changed(s);
            return new Outcome(s, () -> { notifier.welcome(s); notifier.memberJoined(s); });
        }));
    }

    /**
     * Function: confirmFree
     *
     * Confirmación del correo de un alta gratuita: consume el enlace, activa la cuenta PENDING y la suscripción PENDING FREE en una sola
     * transacción. Sin suscripción PENDING FREE abierta: 401 TOKEN_INVALID (y el consumo se deshace).
     */
    public MemberSub confirmFree(UUID tenantId, Supplier<UUID> consumeToken) {
        return emit(write(tenantId, () -> {
            UUID userId = consumeToken.get();
            MemberSub s = subs.openOf(tenantId, userId).filter(x -> x.status() == SubscriptionStatus.PENDING && x.source() == MemberSource.FREE)
                    .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
            MemberSub fresh = locked(s);
            if (fresh.status() != SubscriptionStatus.PENDING) throw new DomainException(ErrorCode.TOKEN_INVALID);
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, Instant.now(), null, false);
            subs.update(u);
            activateAccount(u.userId());
            changed(u);
            return new Outcome(u, () -> { notifier.welcome(u); notifier.memberJoined(u); });
        }));
    }

    // ------------------------------------------------------------------ conciliación

    /**
     * Function: reconcile
     *
     * Lee PayPal (fuera de toda transacción) y aplica su estado. Idempotente. Una fila terminal también se lee: si PayPal cobra, se da de baja allí.
     */
    public MemberSub reconcile(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (cur.source() != MemberSource.PAYPAL || cur.paypalSubscriptionId() == null) return cur;
        return apply(cur, paypal.getSubscription(cur.paypalSubscriptionId()));
    }

    MemberSub apply(MemberSub s, PayPalGateway.RemoteSubscription remote) {
        PayPalStatus status = PayPalStatus.of(remote.status());
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open()) {
            if (status.cancellable()) retireStranded(cur);
            return cur;
        }
        Outcome o = switch (status) {
            case ACTIVE -> activate(cur, remote);
            case SUSPENDED -> write(cur.tenantId(), () -> pastDue(cur));
            case CANCELLED, EXPIRED -> write(cur.tenantId(), () -> remoteEnded(cur));
            default -> new Outcome(cur, null);   // APPROVAL_PENDING, APPROVED y desconocidos: sigue como está
        };
        return emit(o);
    }

    /**
     * Function: retireStranded
     *
     * Terminal aquí pero PayPal cobra (p. ej. una PENDING cerrada que se aprobó tarde): se da de baja allí (mejor esfuerzo, registrado).
     */
    private void retireStranded(MemberSub cur) {
        log.warn("La membresía {} no está vigente aquí pero PayPal la tiene activa: se cancela en PayPal", cur.id());
        tryCancel(cur, NOT_IN_FORCE);
    }

    /**
     * Function: periodFrozenByCancel
     *
     * Regla de la baja al conciliar: con la baja pedida, el periodo de la fila no se mueve aunque PayPal informe otro (lo pagado
     * termina donde estaba). Una fila sin periodo (PENDING) sí lo toma de PayPal. La única excepción, un cobro legítimo ejecutado antes
     * de la petición, no pasa por aquí: lo extiende {@link #recordSale} con la venta, en la misma transacción que sus asientos.
     */
    private static boolean periodFrozenByCancel(MemberSub fresh) {
        return cancelRequested(fresh) && fresh.currentPeriodEnd() != null;
    }

    private Outcome activate(MemberSub s, PayPalGateway.RemoteSubscription remote) {
        // baja pedida pero PayPal sigue cobrando: se reintenta la baja (fuera de la transacción) y, si la confirma, se anota
        boolean stopped = cancelRequested(s) && tryCancel(s, "Baja pedida");
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open()) return new Outcome(fresh, null);
            Instant now = Instant.now();
            if (stopped) {
                subs.confirmCancel(fresh.id(), now);
                fresh = reread(fresh);
            }
            Instant start;
            Instant end;
            if (periodFrozenByCancel(fresh)) {   // PayPal informa el próximo cobro, que no debe ocurrir: el periodo no se mueve
                start = fresh.currentPeriodStart();
                end = fresh.currentPeriodEnd();
            } else if (fresh.succeedsId() != null) {
                // sucesora: su inicio local es el fin de la cancelada (sin hueco aunque PayPal devuelva otro instante) y, hasta su primera
                // venta registrada, su fin es su inicio: nunca un periodo que no se le cobró, venga o no el próximo cobro de PayPal
                start = fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : successorStart(fresh, remote, now);
                end = charged(fresh) ? (remote.nextBillingTime() != null ? remote.nextBillingTime() : plusMonth(start)) : start;
            } else {
                start = remote.startTime() != null ? remote.startTime() : fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now;
                end = remote.nextBillingTime() != null ? remote.nextBillingTime() : plusMonth(start);
            }
            boolean first = fresh.status() == SubscriptionStatus.PENDING;
            boolean recovered = fresh.status() == SubscriptionStatus.PAST_DUE;
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, start, end, fresh.cancelAtPeriodEnd());
            subs.update(u);
            if (first) activateAccount(u.userId());
            if (first || recovered) changed(u);
            if (!first) return new Outcome(u, null);
            // una sucesora aprobada no es un alta: el miembro ya lo era (sin bienvenida ni «miembro nuevo»), solo la confirmación
            return new Outcome(u, u.succeedsId() != null ? () -> notifier.kept(u) : () -> { notifier.welcome(u); notifier.memberJoined(u); });
        });
    }

    public MemberSub markPastDue(MemberSub s) { return emit(write(s.tenantId(), () -> pastDue(s))); }

    private Outcome pastDue(MemberSub s) {
        MemberSub fresh = locked(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return new Outcome(fresh, null);
        MemberSub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        return new Outcome(u, () -> notifier.paymentFailed(u));
    }

    /**
     * Function: remoteEnded
     *
     * PayPal canceló o venció: la baja consta en PayPal. Sin baja pedida se registra con origen PAYPAL ya confirmada (y se avisa al
     * miembro); con la baja pendiente, se confirma. Con periodo pagado por delante conserva el acceso hasta su fin; si no, vence.
     * Dentro de una transacción.
     *
     * Una PENDING con una venta acreditada que PayPal ya terminó se cierra como siempre (con la venta acreditada, sin periodo y SIN
     * reembolso: comportamiento previo, a propósito), pero ya no en silencio: es un huérfano ya acreditado (límite 5 del ADR 0135) que
     * nada más reembolsa, y el aviso, con solo ids, es lo que lo deja a la vista (la consulta de {@code docs/deploy.md} §56 lo lista).
     */
    private Outcome remoteEnded(MemberSub s) {
        MemberSub fresh = locked(s);
        if (!fresh.status().open()) return new Outcome(fresh, null);
        if (fresh.status() == SubscriptionStatus.PENDING) {   // PayPal ya terminó: no hay conciliación que la active (sin la guarda de closeNow)
            if (charged(fresh)) {
                log.warn("La membresía {} de la institución {} tiene una venta acreditada y PayPal terminó su suscripción: se cierra sin periodo y sin reembolso, "
                        + "revisar y reembolsar a mano (docs/deploy.md §56)", fresh.id(), fresh.tenantId());
            }
            return closePending(fresh);
        }
        Instant now = Instant.now();
        boolean first = !cancelRequested(fresh) && subs.requestCancel(fresh.id(), new Cancellation(now, CancelOrigin.PAYPAL, null, null, null, null, now));
        if (!first) subs.confirmCancel(fresh.id(), now);
        MemberSub u = reread(fresh);
        if (notStarted(u, now)) {   // sucesora cancelada desde PayPal antes de su primer cobro: vuelve a «cancelada, acceso hasta…»
            Outcome closed = closeNotStarted(u);
            return new Outcome(closed.sub(), first ? () -> notifier.cancelled(u) : null);
        }
        if (periodAhead(u, now)) return new Outcome(u, first ? () -> notifier.cancelled(u) : null);
        return expireNow(u);
    }

    /**
     * Function: expireNow
     *
     * Vence la fila (ya bajo su bloqueo): pierde el acceso y las matrículas se suspenden tras el commit. Con una sucesora aprobada
     * («mantener») el miembro no se va: sin avisos de vencimiento ni de baja (la sucesora sigue en vigor y la matrícula no cambia).
     */
    private Outcome expireNow(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u);
        if (approvedSuccessor(u).isPresent()) return new Outcome(u, null);
        return new Outcome(u, () -> { notifier.expired(u); notifier.memberLeft(u); });
    }

    /**
     * Function: successorStart
     *
     * Inicio local de una sucesora al aprobarse: el fin de la cancelada a la que releva (el {@code start_time} que se pidió a PayPal).
     * Si PayPal devuelve un instante anterior se toma ese; uno posterior (redondeo) nunca, porque abriría un hueco sin acceso. Sin
     * cancelada legible, el de PayPal o ahora.
     */
    private Instant successorStart(MemberSub fresh, PayPalGateway.RemoteSubscription remote, Instant now) {
        Instant echoed = remote.startTime();
        Instant predecessorEnd = subs.byId(fresh.succeedsId()).map(MemberSub::currentPeriodEnd).orElse(null);
        if (predecessorEnd == null) return echoed != null ? echoed : now;
        return echoed != null && echoed.isBefore(predecessorEnd) ? echoed : predecessorEnd;
    }

    /** ¿Tiene ya una venta registrada (no tardía)? Lo único que da periodo a una sucesora. */
    private boolean charged(MemberSub s) { return payments.lastSale(s.id()).filter(p -> !p.lateCharge()).isPresent(); }

    /**
     * Function: approvedSuccessor
     *
     * La sucesora aprobada (ACTIVE o PAST_DUE) de la fila, si la hay.
     */
    private Optional<MemberSub> approvedSuccessor(MemberSub s) {
        return subs.successorOf(s.id()).filter(x -> x.status() == SubscriptionStatus.ACTIVE || x.status() == SubscriptionStatus.PAST_DUE);
    }

    /**
     * Function: notStarted
     *
     * ¿Sucesora aprobada que aún no cobró nunca? Su primer cobro es su inicio ({@code start_time} en PayPal, que no cobra antes), así
     * que mientras el inicio sea futuro no hay nada pagado.
     */
    static boolean notStarted(MemberSub s, Instant now) {
        return s.succeedsId() != null && s.status() == SubscriptionStatus.ACTIVE && s.currentPeriodStart() != null && s.currentPeriodStart().isAfter(now);
    }

    /**
     * Function: closeNotStarted
     *
     * Cierra (CANCELLED) una sucesora que nunca cobró, con su baja ya confirmada en PayPal (spec §4.3): el miembro queda como antes de
     * «mantener» (la cancelada sigue con su fecha). Bajo el bloqueo de la fila; sin avisos (los da quien la cancela).
     */
    private Outcome closeNotStarted(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
        subs.update(u);
        changed(u);
        return new Outcome(u, null);
    }

    /**
     * Function: closeNow
     *
     * Cierra (CANCELLED) una PENDING que no cobra y borra su cuenta si sigue PENDING (nunca llegó a ser miembro). Bajo el bloqueo de la
     * fila, SOLO sobre una suscripción PENDING abierta de ese mismo usuario y SOLO si esta alta creó la cuenta ({@code created_account}):
     * un admin puede poner cualquier cuenta en PENDING y una cuenta que ya existía (alta con sesión abandonada) nunca se borra (F4).
     *
     * Y SOLO si aún no cobró (R6): quien decide cerrar leyó PayPal (APPROVAL_PENDING, o no existe) ANTES de bloquear la fila, y el primer
     * cobro, legítimo, pudo registrarse entretanto. Con una venta no tardía ({@link #charged}) la fila se devuelve tal cual (PENDING, sin
     * aviso, con su cuenta): PayPal ya cobra y la conciliación que sigue a esa venta, o el repaso siguiente, la activa. Los llamadores que
     * reaccionan a la fila devuelta ya contemplan una PENDING que no se pudo cerrar (la aprobada por PayPal que se concilia).
     */
    private Outcome closeNow(MemberSub fresh) {
        if (fresh.status() != SubscriptionStatus.PENDING) throw new IllegalStateException("closeNow sobre una suscripción no PENDING");
        if (charged(fresh)) {
            log.warn("La membresía {} de la institución {} ya tiene una venta registrada: no se cierra, la concilia PayPal", fresh.id(), fresh.tenantId());
            return new Outcome(fresh, null);
        }
        return closePending(fresh);
    }

    /**
     * Function: closePending
     *
     * El cierre en sí, sin la guarda de {@link #closeNow}: para quien ya sabe por PayPal que la suscripción terminó ({@link #remoteEnded}:
     * CANCELLED o EXPIRED) y que por tanto nunca la va a activar; dejarla PENDING la bloquearía para siempre.
     */
    private Outcome closePending(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), false);
        subs.update(u);
        if (subs.createdAccount(fresh.id())) accounts.deleteIfPending(fresh.userId());
        return new Outcome(u, null);
    }

    // ------------------------------------------------------------------ cobros y reembolsos (spec B §4.5)

    /**
     * Class: SaleRecorded
     *
     * Resultado de asentar una venta: la nota del evento y, si fue un cobro tardío recién registrado, su pago (para reembolsarlo).
     * {@code orphan}: lo fue por llegar a una fila cerrada que nunca tuvo periodo ni baja ({@link #isOrphanCharge}), no por una baja pedida.
     */
    private record SaleRecorded(String note, boolean late, UUID latePaymentId, boolean orphan) {
        SaleRecorded(String note, boolean late, UUID latePaymentId) { this(note, late, latePaymentId, false); }
    }

    /**
     * Function: recordSale
     *
     * Pago de membresía y sus asientos (bruto, tarifa y comisión) en UNA transacción, bajo el bloqueo de la fila (la baja se registra
     * bajo el mismo bloqueo: la comparación con su fecha es exacta). La venta y los asientos son únicos: un reintento no duplica nada.
     * Después concilia (extiende el periodo; un PAST_DUE vuelve a ACTIVE). La comisión del plan vigente y la tarifa estimada se
     * resuelven antes de abrir la transacción y quedan fijadas en el pago; si esa consulta falla, se relanza sin escribir nada. Si
     * PayPal no responde al conciliar, se relanza: PayPal reintenta.
     *
     * Con la baja pedida (spec §4.1.3): un cobro ejecutado DESPUÉS de la petición es tardío ({@link #refundLateCharge}); uno anterior o del
     * mismo instante es legítimo, se asienta como hoy y extiende el periodo en la misma transacción ({@link #extendForLegitimateSale}),
     * porque la conciliación de una fila con la baja pedida no lo mueve.
     *
     * Una fila cerrada que nunca tuvo periodo ni baja ({@link #isOrphanCharge}: la PENDING que cerró el barrido o el cambio a PagoPlux)
     * no puede tener un cobro legítimo, así que PayPal cobró porque la persona aprobó tarde: el cobro se trata como tardío por la misma
     * ruta (sin asientos, reembolso entero, baja en PayPal con otro motivo), decida lo que decida su fecha. La fila no se reabre.
     *
     * Parameters:
     *
     *    s    - Suscripción del miembro a la que llegó la venta.
     *    sale - Venta ya validada (id, importe en centavos, hora de cobro y tarifa de PayPal), o {@code null} si no era válida.
     *
     * Returns:
     *
     *    La nota para guardar junto al evento de PayPal ({@code null} = sin nota).
     */
    public String recordSale(MemberSub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la membresía {}", s.id());
            reconcile(s);
            return "invalid sale";
        }
        // la fecha de la petición nunca cambia una vez escrita y una fila cerrada sin periodo ni baja no se reabre ni recibe una baja: si ya
        // es tardío o huérfano, lo será bajo el bloqueo (y no hacen falta los cargos)
        MemberSub current = subs.byId(s.id()).orElse(s);
        boolean lateAlready = isLateCharge(current, sale, false) || isOrphanCharge(current);
        SaleCharges charges = lateAlready ? null : SaleCharges.of(sale.amountCents(), sale.feeCents(), terms.estimateProcessorFeeCents(sale.amountCents()),
                terms.commissionPct(s.tenantId()));
        SaleRecorded recorded;
        try {
            recorded = write(s.tenantId(), () -> {
                MemberSub fresh = locked(s);
                boolean orphan = isOrphanCharge(fresh);
                if (orphan || isLateCharge(fresh, sale, true)) {
                    Optional<UUID> late = payments.recordLateCharge(s.tenantId(), s.id(), sale.amountCents(), sale.saleId(), sale.paidAt());
                    String note = orphan ? ORPHAN_CHARGE : LATE_CHARGE;
                    return new SaleRecorded(late.isPresent() ? note : alreadyRecorded(s, sale).orElse(note), true, late.orElse(null), orphan);
                }
                Optional<UUID> inserted = payments.recordSale(s.tenantId(), s.id(), sale.amountCents(), sale.saleId(), sale.paidAt(), charges);
                // venta ya registrada: si es la de esta suscripción, su asiento entró con ella; si es de otra (o de un plan), no se toca nada
                if (inserted.isEmpty()) return new SaleRecorded(alreadyRecorded(s, sale).orElse(null), false, null);
                UUID paymentId = inserted.get();
                // P5: el libro mayor no comprueba que pago e institución casen; se verifica con la fila del pago antes de asentar
                if (!subs.paymentOwner(paymentId).map(o -> o.consistent(s.tenantId())).orElse(false)) throw new TenantMismatch();
                ledger.recordSale(s.tenantId(), paymentId, sale.amountCents(), charges, sale.paidAt());
                extendForLegitimateSale(fresh, sale.paidAt());
                return new SaleRecorded(null, false, null);
            });
        } catch (TenantMismatch e) {   // se deshizo el pago entero: ni cobro ni asiento
            log.warn("Venta de PayPal de la membresía {}: la institución del pago no coincide; no se asienta", s.id());
            return TENANT_MISMATCH;
        }
        if (recorded.late()) {
            if (recorded.latePaymentId() != null) {   // un reenvío no vuelve a reembolsar ni a avisar: si el primero falló, el tic lo reintenta
                if (recorded.orphan()) {
                    log.warn("Cobro huérfano: la venta {} llegó a la membresía {} de la institución {}, cerrada y sin haber tenido periodo; se reembolsa entero",
                            sale.saleId(), s.id(), s.tenantId());
                }
                refundLateCharge(s, recorded.latePaymentId(), recorded.orphan() ? NOT_IN_FORCE : "Baja pedida");
            }
            return recorded.note();
        }
        reconcile(s);
        return recorded.note();
    }

    /**
     * Function: isLateCharge
     *
     * ¿Cobro tardío? Solo con la hora del cobro de PayPal: una venta sin fecha legible se trata como legítima (nunca se compara la hora
     * de llegada, spec §4.1) y, con la baja pedida, se registra en voz alta ({@code warn}) para revisarla.
     */
    private static boolean isLateCharge(MemberSub s, PayPalSubscriptionHandler.Sale sale, boolean warn) {
        if (!sale.paidAtKnown()) {
            if (warn && s.cancellation() != null) {
                log.warn("Venta {} de la membresía {} sin fecha de cobro legible con la baja pedida: se trata como legítima, revisar", sale.saleId(), s.id());
            }
            return false;
        }
        return Cancellation.isLateCharge(s.cancellation(), sale.paidAt());
    }

    /**
     * Function: isOrphanCharge
     *
     * ¿Cobro huérfano? Una venta de una fila cerrada ({@code CANCELLED} o {@code EXPIRED}), sin baja pedida y que nunca tuvo periodo: nunca
     * fue miembro, y el primer cobro legítimo la activa y le da periodo. Se decide por el estado de la fila, no por la fecha del cobro
     * (una venta sin fecha legible también lo es). Las tres condiciones a la vez: una fila que sí tuvo periodo, o con baja, sigue las
     * reglas de siempre ({@link #isLateCharge}, o la renovación legítima que reabre una vencida).
     */
    private static boolean isOrphanCharge(MemberSub fresh) {
        return !fresh.status().open() && fresh.cancellation() == null && fresh.currentPeriodEnd() == null;
    }

    /**
     * Function: alreadyRecorded
     *
     * Nota si la venta ya estaba registrada en el pago de OTRA suscripción (o de un plan); vacío si es de esta.
     */
    private Optional<String> alreadyRecorded(MemberSub s, PayPalSubscriptionHandler.Sale sale) {
        return subs.saleOwner(sale.saleId()).filter(o -> !s.id().equals(o.memberSubscriptionId())).map(o -> {
            log.warn("Venta de PayPal de la membresía {} ya registrada en el pago {} de otra suscripción", s.id(), o.paymentId());
            return SALE_OF_ANOTHER;
        });
    }

    /**
     * Function: extendForLegitimateSale
     *
     * Cobro legítimo con la baja pedida (dentro de la transacción del cobro, bajo el bloqueo y solo si la venta se insertó ahora): si es
     * la renovación (cobrado en los últimos {@link #RENEWAL_WINDOW} del periodo o después de su fin), el periodo se alarga un mes desde
     * su fin, como lo haría PayPal desde su fecha de cobro. Uno anterior ya está reflejado en el periodo (p. ej. el primero, cuyo fin
     * fijó la activación) y no lo mueve. La baja sigue pedida y vale para el fin del periodo nuevo.
     *
     * Un cobro que se conserva siempre da su periodo, sea cual sea el orden de la baja, su confirmación, el repaso y la venta (como
     * billing): EXPIRED con la baja confirmada y el periodo ya pasado (vencida porque se canceló, p. ej. por el repaso antes de que
     * llegara la venta) se reabre ACTIVE, aún marcada, con el periodo nuevo y {@link MembershipChanged}, solo si ese periodo sigue por
     * delante. Nunca una vencida hace tiempo (lo que pagaría ya terminó) ni una vencida por un reembolso de la institución (su periodo
     * seguía por delante al vencer: la institución terminó el acceso a propósito).
     */
    private void extendForLegitimateSale(MemberSub fresh, Instant paidAt) {
        Instant end = fresh.currentPeriodEnd();
        if (!cancelRequested(fresh) || end == null || paidAt.isBefore(end.minus(RENEWAL_WINDOW))) return;
        Instant now = Instant.now();
        Instant newEnd = plusMonth(end);
        SubscriptionStatus status = fresh.status();
        if (status == SubscriptionStatus.EXPIRED) {
            boolean expiredByCancel = fresh.cancellation() != null && !fresh.cancellation().pending() && !end.isAfter(now);
            if (!expiredByCancel || !newEnd.isAfter(now)) return;
            status = SubscriptionStatus.ACTIVE;
            log.warn("Venta legítima de la membresía {} vencida tras su baja: se reabre hasta {}", fresh.id(), newEnd);
        } else if (status != SubscriptionStatus.ACTIVE && status != SubscriptionStatus.PAST_DUE) {
            return;
        }
        MemberSub u = fresh.with(status, end, newEnd, true);
        subs.update(u);
        if (fresh.status() == SubscriptionStatus.EXPIRED) changed(u);
    }

    /**
     * Function: refundLateCharge
     *
     * Cobro tardío recién registrado (sin asientos, periodo intacto, sin aviso): fuera de toda transacción se reembolsa entero en PayPal
     * (si falla, el tic rápido de billing lo reintenta con la misma clave) y se vuelve a pedir la baja, esté la fila como esté (PayPal
     * acaba de cobrar: si ya no cobra, {@link #cancelStrict} lo da por bueno); si lo acepta y la baja estaba pendiente, se confirma.
     * {@code cancelReason} es el motivo que se da a PayPal («Baja pedida» tras una baja; {@link #NOT_IN_FORCE} en un cobro huérfano, cuya
     * fila ya está cerrada y no tiene baja que confirmar). Nunca lanza.
     */
    private void refundLateCharge(MemberSub s, UUID paymentId, String cancelReason) {
        log.warn("Cobro tardío {} de la membresía {}: se reembolsa entero", paymentId, s.id());
        payments.refundLateCharge(paymentId);
        try {
            MemberSub cur = subs.byId(s.id()).orElse(s);
            if (!chargedByPayPal(cur) || !tryCancel(cur, cancelReason)) return;   // sin confirmar: el tic rápido la reintenta
            if (cur.status().open() && cur.cancellation() != null && cur.cancellation().pending()) emit(confirmed(cur));
        } catch (RuntimeException e) {
            log.warn("Cobro tardío de la membresía {}: no se pudo reintentar la baja ({})", s.id(), e.getClass().getSimpleName());
        }
    }

    /** Pago e institución no casan dentro de la transacción del cobro: deshace el pago recién insertado. */
    private static final class TenantMismatch extends RuntimeException {
        TenantMismatch() { super(null, null, false, false); }
    }

    // ------------------------------------------------------------------ prepago con PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP)

    /** Valor de {@code billing_payment.provider} de los cobros de PagoPlux. */
    static final String PAGOPLUX = "PAGOPLUX";

    /**
     * Class: Prepaid
     *
     * Resultado de asentar un cobro prepago: el pago y, si se aplicó ahora, el cambio de la fila con su aviso (tras el commit).
     */
    private record Prepaid(UUID paymentId, Outcome outcome) { }

    /**
     * Function: activatePrepaid
     *
     * Cobro prepago de PagoPlux de la fila {@code PAGOPLUX} indicada (el {@code fulfill} de la SPI; la liquidación lo llama fuera de toda
     * transacción). Devuelve el id de {@code billing_payment}. En UNA transacción bajo la institución (RLS) y el bloqueo de la fila: el pago
     * ({@code paypal_sale_id} nulo, tarifa estimada de PagoPlux y comisión del plan vigente), sus asientos (venta, tarifa y comisión) y el
     * cambio de la fila: una PENDING pasa a ACTIVE con un mes desde el cobro (nunca después de ahora), activa la cuenta PENDING y avisa como
     * un alta; una ACTIVE (o PAST_DUE) se alarga un mes desde {@code max(fin, ahora)} y se reinicia el aviso «termina el…». Si tenía la
     * baja pedida, pagar es renovar: se quita la baja ({@link MemberSubscriptionStore#reopenRenewing}, que conserva el motivo) salvo que
     * otra abierta del usuario ya renueve (índice {@code member_sub_one_renewing}): entonces la marca se queda y el periodo se alarga
     * igual. Siempre {@link MembershipChanged} tras el commit.
     *
     * Idempotente por {@code (PAGOPLUX, transactionId)}: lo decide el índice único del pago (dos llamadas solapadas esperan además en el
     * bloqueo de la fila); si el pago ya existía se devuelve su id sin ningún efecto. Una fila que no puede recibir el cobro es un conflicto
     * permanente que se lanza ANTES de escribir nada (la liquidación deja el pedido en revisión): 404 {@code NOT_FOUND} si no existe en esa
     * institución; 409 {@code BILLING_STATE} si es de otra fuente, está cerrada (CANCELLED/EXPIRED) o es una PENDING cuya cuenta ya no
     * existe. Una cuenta suspendida se trata como en PayPal: el dinero se asienta y la fila se activa, pero la cuenta no se toca (sigue sin
     * entrar); lo mismo con la institución suspendida.
     *
     * Parameters:
     *
     *    tenantId             - Institución de la fila.
     *    memberSubscriptionId - Fila {@code PAGOPLUX} que recibe el cobro.
     *    transactionId        - {@code id_transaccion} de PagoPlux; con el proveedor, la clave de idempotencia.
     *    amountCents          - Importe cobrado, positivo.
     *    paidAt               - Hora del pago; si es nula o futura, ahora.
     *
     * Returns:
     *
     *    El id de {@code billing_payment}, nuevo o el ya registrado.
     *
     * Throws:
     *
     *    DomainException - 422 {@code VALIDATION} si falta algún dato; 404 {@code NOT_FOUND} si la fila no existe en la institución; 409
     *    {@code BILLING_STATE} si es de otra fuente, está cerrada o su cuenta ya no existe.
     */
    public UUID activatePrepaid(UUID tenantId, UUID memberSubscriptionId, String transactionId, int amountCents, Instant paidAt) {
        if (tenantId == null) throw new DomainException(ErrorCode.VALIDATION, "tenantId");
        if (memberSubscriptionId == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        if (transactionId == null || transactionId.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "transactionId");
        if (amountCents <= 0) throw new DomainException(ErrorCode.VALIDATION, "amountCents");
        // como en recordSale: tarifa y comisión se resuelven antes de abrir la transacción; si fallan, no se escribe nada (y se reintenta)
        SaleCharges charges = SaleCharges.of(amountCents, null, terms.estimateFeeCents(PAGOPLUX, amountCents), terms.commissionPct(tenantId));
        Prepaid done = write(tenantId, () -> {
            subs.lock(memberSubscriptionId);
            MemberSub fresh = subs.byId(memberSubscriptionId).filter(s -> tenantId.equals(s.tenantId()))
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (!acceptsPrepaid(fresh)) {
                // el reintento de un cobro ya asentado cuya fila cambió después (p. ej. vencida) devuelve ese pago, sin conflicto
                Optional<UUID> recorded = payments.externalPaymentId(PAGOPLUX, transactionId);
                if (recorded.isPresent()) return new Prepaid(recorded.get(), null);
                throw new DomainException(ErrorCode.BILLING_STATE);
            }
            Instant now = Instant.now();
            Instant paid = paidAt != null ? paidAt : now;
            Optional<UUID> inserted = payments.recordExternalSale(PAGOPLUX, tenantId, fresh.id(), amountCents, transactionId, paid, charges);
            if (inserted.isEmpty()) return new Prepaid(payments.externalPaymentId(PAGOPLUX, transactionId).orElseThrow(), null);   // ya asentado
            UUID paymentId = inserted.get();
            // P5, como recordSale: pago e institución deben casar antes de asentar (si no, se deshace todo)
            if (!subs.paymentOwner(paymentId).map(o -> o.consistent(tenantId)).orElse(false)) throw new DomainException(ErrorCode.BILLING_STATE);
            ledger.recordSale(tenantId, paymentId, amountCents, charges, paid);
            return new Prepaid(paymentId, prepaidPeriod(fresh, paid.isAfter(now) ? now : paid, now));
        });
        if (done.outcome() != null) emit(done.outcome());
        return done.paymentId();
    }

    /**
     * Function: renewPrepaid
     *
     * «Renovar» de una persona con sesión (spec 2026-11-18 §4.6 MEMBERSHIP y §7): la fila {@code PAGOPLUX} que pagará con PagoPlux. Su
     * ACTIVE prepago si la tiene (el cobro la alarga desde {@code max(fin, ahora)}, también si ya terminó y el repaso aún no la venció), si
     * no su PENDING prepago, y si no tiene ninguna abierta crea una PENDING al precio de la oferta de hoy (p. ej. tras vencer la anterior),
     * sin cuenta nueva (cerrarla nunca la borra). 409 {@code MEMBERSHIP_EXISTS} si tiene abierta una de otra fuente (PayPal, gratuita o
     * manual, marcada o no): pagar aparte duplicaría el periodo y una sin marcar violaría {@code member_sub_one_renewing}.
     *
     * La creación, bajo el candado de altas de la institución (que recuenta su tope por hora y vuelve a mirar las abiertas: dos pestañas
     * a la vez reciben la misma fila). Sin llamadas remotas. Quien llama comprueba antes PagoPlux y la venta.
     *
     * Parameters:
     *
     *    tenantId - Institución del miembro.
     *    userId   - Persona con sesión que renueva.
     *
     * Returns:
     *
     *    El id de la fila {@code PAGOPLUX} que pagará el cobro.
     *
     * Throws:
     *
     *    DomainException - 409 {@code MEMBERSHIP_EXISTS} si tiene abierta una de otra fuente; {@code RATE_LIMITED} si la institución llegó al
     *    tope de altas por hora.
     */
    public UUID renewPrepaid(UUID tenantId, UUID userId) {
        Optional<UUID> open = prepaidToPay(subs.openAllOf(tenantId, userId));
        if (open.isPresent()) return open.get();
        MemberSub pending = MemberSub.pending(tenantId, userId, offers.get(tenantId).priceCents(), MemberSource.PAGOPLUX);
        try {
            return write(tenantId, () -> {
                subs.lockJoins(tenantId);
                Optional<UUID> raced = prepaidToPay(subs.openAllOf(tenantId, userId));
                if (raced.isPresent()) return raced.get();
                if (subs.createdLastHour(tenantId) >= MembershipJoinService.JOINS_PER_TENANT_PER_HOUR) {
                    throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", 3600);
                }
                subs.insert(pending);   // la cuenta ya existía: cerrar esta PENDING nunca la borra
                return pending.id();
            });
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);   // otra abierta sin marcar apareció a la vez
        }
    }

    /**
     * Function: prepaidToPay
     *
     * La abierta que «Renovar» paga (la ACTIVE prepago y, si no, la PENDING prepago); vacío sin abiertas; 409 si alguna es de otra fuente.
     */
    private static Optional<UUID> prepaidToPay(List<MemberSub> open) {
        if (open.stream().anyMatch(s -> s.source() != MemberSource.PAGOPLUX)) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        return open.stream().filter(s -> s.status() == SubscriptionStatus.ACTIVE).findFirst()
                .or(() -> open.stream().filter(s -> s.status() == SubscriptionStatus.PENDING).findFirst())
                .map(MemberSub::id);
    }

    /**
     * Function: acceptsPrepaid
     *
     * ¿Puede la fila (bajo su bloqueo) recibir un cobro prepago? De PagoPlux y abierta; una PENDING, solo si su cuenta aún existe.
     */
    private boolean acceptsPrepaid(MemberSub fresh) {
        if (fresh.source() != MemberSource.PAGOPLUX) return false;
        return switch (fresh.status()) {
            case ACTIVE, PAST_DUE -> true;
            case PENDING -> accounts.findById(fresh.userId()).isPresent();
            case CANCELLED, EXPIRED -> false;
        };
    }

    /**
     * Function: prepaidPeriod
     *
     * El cambio de la fila por un cobro prepago ya asentado (dentro de la transacción y bajo el bloqueo). {@code start}: el cobro, nunca después de ahora.
     */
    private Outcome prepaidPeriod(MemberSub fresh, Instant start, Instant now) {
        if (fresh.status() == SubscriptionStatus.PENDING) {
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, start, plusMonth(start), false);
            subs.update(u);
            activateAccount(u.userId());
            changed(u);
            return new Outcome(u, () -> { notifier.welcome(u); notifier.memberJoined(u); });
        }
        Instant end = fresh.currentPeriodEnd();
        boolean running = end != null && end.isAfter(now);
        Instant periodStart = running && fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now;
        MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, periodStart, plusMonth(running ? end : now), fresh.cancelAtPeriodEnd()).withExpiringNotified(null);
        subs.update(u);
        // pagar una cancelada con periodo por delante es renovar: la baja deja de estar en pie. Después del update (que no desmarca una fila
        // con la baja pedida). Si otra abierta del usuario ya renueva, quitar la marca violaría member_sub_one_renewing: se queda y la
        // fila termina al fin del periodo nuevo (el dinero ya está asentado y el periodo, alargado).
        if (cancelRequested(fresh) && !subs.reopenRenewing(fresh.id())) {
            log.warn("Cobro prepago de la membresía {} con la baja pedida: otra abierta del usuario ya renueva, la baja se conserva", fresh.id());
        }
        changed(u);
        return new Outcome(u, null);
    }

    /**
     * Function: recordReversal
     *
     * Dentro de la transacción de billing, con la fila del pago bloqueada: asiento negativo limitado a lo que queda por reembolsar e
     * idempotente por la referencia externa (un reenvío no deja nota; uno nuevo sin nada por reembolsar sí). El aviso sale tras ese
     * commit y en una transacción NUEVA bajo la institución: en {@code afterCommit} los recursos de la transacción terminada siguen
     * ligados y una REQUIRED se uniría a ella (sus escrituras se perderían).
     *
     * Parameters:
     *
     *    r - Reembolso o reversión con pago, institución, tipo, importe y referencia externa.
     *
     * Returns:
     *
     *    La nota para el evento: {@code TENANT_MISMATCH} si la institución del pago no es la de su membresía, {@code NOTHING_TO_REFUND} si
     *    no quedaba nada por reembolsar; {@code null} si se asentó o era un reenvío.
     */
    public String recordReversal(PayPalSubscriptionHandler.Reversal r) {
        // P5: la institución sale de la fila del pago y debe ser la de la membresía a la que apunta; si no, no se asienta (nota en el evento)
        // y, sin asiento, billing tampoco marca el pago REFUNDED: queda para revisión y un ADJUSTMENT.
        if (!subs.paymentOwner(r.paymentId()).map(o -> o.consistent(r.tenantId())).orElse(false)) {
            log.warn("Reembolso del pago {}: la institución del pago no coincide con la de su membresía; no se asienta", r.paymentId());
            return TENANT_MISMATCH;
        }
        if (ledger.hasReference(r.kind(), r.externalRef())) return null;   // reenvío del mismo reembolso
        MembershipPayments.PaymentCharges charges = payments.charges(r.paymentId()).orElseThrow(() -> new IllegalStateException("pago sin fila"));
        long debited = ledger.recordReversal(r.tenantId(), r.paymentId(), r.kind(), r.amountCents(), r.externalRef(), charges);
        if (debited == 0) return NOTHING_TO_REFUND;
        afterCommit(() -> {
            try {
                TenantContext.runAs(r.tenantId(), () -> newTx.executeWithoutResult(st -> notifier.refund(r.tenantId(), debited)));
            } catch (RuntimeException e) {
                log.warn("Aviso de reembolso no enviado para la institución {} ({})", r.tenantId(), e.getClass().getSimpleName());
            }
        });
        return null;
    }

    // ------------------------------------------------------------------ baja del miembro

    /**
     * Function: cancelByMember
     *
     * «Cancelar suscripción» del propio miembro (origen SELF, motivo opcional): ver {@link #requestCancel}. Nunca falla porque PayPal
     * falle; repetirla no hace nada. 404 sin suscripción abierta; 409 BILLING_STATE si la abierta aún espera la aprobación en PayPal.
     *
     * Con «mantener» (spec §4.3) la baja es la de la sucesora, la abierta más reciente: si aún no cobró nunca se cierra (CANCELLED)
     * al confirmarla PayPal y el miembro vuelve a «cancelada, acceso hasta…»; si espera la aprobación en PayPal se retira como un
     * checkout abandonado (si PayPal ya la aprobó, se concilia y se le pide la baja).
     *
     * Parameters:
     *
     *    tenantId - Institución del miembro.
     *    userId   - Miembro que cancela.
     *    reason   - Motivo opcional.
     *
     * Returns:
     *
     *    La suscripción tras la baja.
     *
     * Throws:
     *
     *    DomainException - 404 si no tiene suscripción abierta; 409 {@code BILLING_STATE} si la abierta espera la aprobación en PayPal.
     */
    public MemberSub cancelByMember(UUID tenantId, UUID userId, CancelReason reason) {
        List<MemberSub> open = subs.openAllOf(tenantId, userId);
        if (open.isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        MemberSub s = open.get(open.size() - 1);
        if (s.succeedsId() != null && s.status() == SubscriptionStatus.PENDING) {
            try {
                s = abandonPending(s);
            } catch (DomainException e) {   // PayPal no deja leerla: nunca 502; se sigue con la cancelada y el repaso la retira después
                if (!paypalUnavailable(e)) throw e;
                log.warn("Baja del miembro: no se pudo retirar la sucesora {} ({}); se sigue con la cancelada", s.id(), e.getClass().getSimpleName());
                if (open.size() < 2) return s;
                s = open.get(open.size() - 2);
            }
            if (!s.status().open()) return s;
        }
        return requestCancel(s, CancelOrigin.SELF, reason, userId, null);
    }

    /**
     * Function: requestCancel
     *
     * Baja con la intención primero (spec §4.1). En una transacción corta bajo el bloqueo de la fila: si no está abierta o ya tiene la
     * baja pedida, se devuelve tal cual y sin aviso; una PENDING del propio miembro (SELF) da 409 BILLING_STATE y la de otro origen se
     * deja como está; una que no cobra PayPal registra la baja confirmada y vence al instante; una de PayPal la registra pendiente.
     * Una prepago de PagoPlux registra la baja confirmada igual (no hay nada que cancelar fuera) pero NO corta el acceso ya pagado: queda
     * marcada y vence al fin del periodo ({@link #isDue}); solo si el periodo ya terminó vence en el acto, como las demás.
     * Después, fuera de la transacción, se pide a PayPal y, si lo confirma, se anota (y vence si no le queda periodo pagado). Si
     * PayPal falla, la fila queda abierta, marcada y pendiente: {@link #inForce} ya la da por terminada al fin del periodo y
     * {@link #retryPendingCancels} la reintenta. Los avisos salen tras el commit y una sola vez (solo quien registró la petición):
     * al miembro, «cancelada» si conserva el acceso (orígenes SELF y PAYPAL); a los administradores, «un miembro canceló» con el
     * motivo (origen SELF).
     *
     * Parameters:
     *
     *    s      - Suscripción a dar de baja.
     *    origin - Quién la origina ({@link CancelOrigin}).
     *    reason - Motivo opcional; nulo equivale a ninguno.
     *    actor  - Usuario que la pidió, o nulo si fue el sistema.
     *    note   - Nota interna.
     *
     * Returns:
     *
     *    La fila resultante, que puede seguir abierta (baja pendiente o con periodo pagado por delante) o haber vencido.
     */
    public MemberSub requestCancel(MemberSub s, CancelOrigin origin, CancelReason reason, UUID actor, String note) {
        CancelReason r = reason == null ? CancelReason.NONE : reason;
        Requested req = write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open() || cancelRequested(fresh)) return new Requested(new Outcome(fresh, null), false);
            if (fresh.status() == SubscriptionStatus.PENDING) {
                if (origin == CancelOrigin.SELF) throw new DomainException(ErrorCode.BILLING_STATE);
                return new Requested(new Outcome(fresh, null), false);
            }
            Instant now = Instant.now();
            boolean atPayPal = chargedByPayPal(fresh);
            subs.requestCancel(fresh.id(), new Cancellation(now, origin, r.code(), r.text(), actor, note, atPayPal ? null : now));
            MemberSub marked = reread(fresh);
            // lo pagado de una prepago no se corta (Review Focus 5): vence al fin del periodo, sin PayPal de por medio
            boolean paidAhead = marked.source() == MemberSource.PAGOPLUX && periodAhead(marked, now);
            return new Requested(atPayPal || paidAhead ? new Outcome(marked, null) : expireNow(marked), true);
        });
        MemberSub cur = emit(req.outcome());
        if (!req.written()) return cur;
        if (cur.status().open() && chargedByPayPal(cur)) {
            try {
                if (tryCancel(cur, "Baja pedida")) cur = emit(confirmed(cur));
            } catch (RuntimeException e) {   // la baja ya está registrada: el tic rápido la reintenta
                log.warn("Baja de la membresía {} registrada y pendiente de confirmar en PayPal ({})", cur.id(), e.getClass().getSimpleName());
            }
        }
        notifyCancelRequested(cur, origin, r);
        return cur;
    }

    /**
     * Function: endNowAfterRefund
     *
     * La institución reembolsó el último pago (spec §4.4): el acceso termina en el acto. Bajo el bloqueo de la fila y dentro de la
     * transacción del llamador (la del asiento del reembolso), la fila abierta vence y {@link MembershipChanged} sale tras el commit,
     * sin los avisos de vencimiento ni de baja (el miembro recibe el de la cancelación por la institución). La baja pedida sigue su
     * curso: si PayPal aún no la confirmó, {@link #retryPendingCancels} la reintenta aunque la fila ya esté vencida.
     */
    public MemberSub endNowAfterRefund(MemberSub s) {
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (fresh.status() != SubscriptionStatus.ACTIVE && fresh.status() != SubscriptionStatus.PAST_DUE) return fresh;
            MemberSub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
            subs.update(u);
            changed(u);
            return u;
        });
    }

    /**
     * Function: notifyCancelRequested
     *
     * Avisos de una baja recién registrada, ya fuera de la transacción. «Cancelada» solo si conserva el acceso: si venció, avisó {@link #expireNow}.
     */
    private void notifyCancelRequested(MemberSub s, CancelOrigin origin, CancelReason reason) {
        // una sucesora cerrada sin cobrar: el miembro sigue con la cancelada y su fecha de fin (la del inicio de la sucesora)
        boolean keepsAccess = (s.status().open() || (s.succeedsId() != null && s.status() == SubscriptionStatus.CANCELLED)) && periodAhead(s, Instant.now());
        emit(new Outcome(s, () -> {
            if (keepsAccess && (origin == CancelOrigin.SELF || origin == CancelOrigin.PAYPAL)) notifier.cancelled(s);
            if (origin == CancelOrigin.SELF) notifier.memberCancelled(s, reason);
            if (origin == CancelOrigin.USER_SUSPENDED) notifier.cancelledBySuspension(s);
            if (origin == CancelOrigin.TENANT_SUSPENDED) notifier.cancelledByTenantSuspension(s.tenantId(), List.of(s.userId()));
        }));
    }

    /**
     * Function: cancelForSuspendedUser
     *
     * Cuenta suspendida (spec §4.4): corta el cobro de cada suscripción abierta de PayPal del usuario en esa institución (puede haber
     * una sucesora). Las que ya tienen la baja pedida se dejan como están; una PENDING (checkout sin aprobar) no cobra y se cierra en
     * local como hace el repaso con las abandonadas: si PayPal la aprueba tarde, la conciliación la da de baja allí. Si ya cobró su primer
     * cobro, {@link #closeNow} no la cierra (R6): la conciliación la activa y el repaso siguiente le pide la baja como a las demás. Un
     * fallo en una fila se registra y sigue con las demás; nunca lanza (no deshace la suspensión).
     */
    public void cancelForSuspendedUser(UUID tenantId, UUID userId) {
        for (MemberSub s : subs.openAllOf(tenantId, userId)) {
            if (s.source() != MemberSource.PAYPAL) continue;
            try {
                cancelForSuspendedUser(s);
            } catch (RuntimeException e) {
                log.warn("Cuenta suspendida: no se pudo cortar el cobro de la membresía {} ({})", s.id(), e.getClass().getSimpleName());
            }
        }
    }

    private void cancelForSuspendedUser(MemberSub s) {
        if (s.status() != SubscriptionStatus.PENDING) {
            requestCancel(s, CancelOrigin.USER_SUSPENDED, CancelReason.NONE, null, null);
            return;
        }
        emit(write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: cancelForSuspendedTenant
     *
     * Institución suspendida (spec §4.5): registra en una sola sentencia la baja (origen TENANT_SUSPENDED, pendiente de confirmar) de
     * todas sus membresías que cobra PayPal y aún no la tenían, y avisa a cada miembro marcado. No llama a PayPal: el tic de reintento
     * de bajas las pide (500 por pasada). Las filas conservan su periodo: si la institución se reactiva antes del fin, sus miembros
     * vuelven a ser vigentes sin tocar nada. Las PENDING no se marcan: las cierra el repaso ({@link #cancelForSuspendedTenant(MemberSub)}).
     * Devuelve cuántas marcó.
     */
    public int cancelForSuspendedTenant(UUID tenantId) {
        List<UUID> marked = subs.requestCancelForTenant(tenantId,
                new Cancellation(Instant.now(), CancelOrigin.TENANT_SUSPENDED, null, null, null, null, null));
        if (!marked.isEmpty()) {
            log.info("Institución {} suspendida: {} membresías con la baja pedida", tenantId, marked.size());
            notifier.cancelledByTenantSuspension(tenantId, marked.stream().distinct().toList());
        }
        return marked.size();
    }

    // ------------------------------------------------------------------ «Mantener mi suscripción» (spec §4.3)

    /**
     * Function: keepable
     *
     * La cancelada que se puede mantener entre las abiertas de un miembro: la más reciente ACTIVE o PAST_DUE con la baja pedida y al
     * menos {@link #KEEP_MIN_LEFT} de periodo por delante. Vacío si alguna abierta ACTIVE o PAST_DUE se renueva (sin baja pedida: ya hay
     * una sucesora aprobada o nunca canceló) o hay una sucesora aprobada sin empezar, aunque su baja esté pendiente en PayPal (nunca una
     * sucesora de la sucesora). Una sucesora PENDING no lo impide: «mantener» la retira antes de crear otra. Una prepago de PagoPlux
     * cancelada nunca es candidata ({@code continue}: «mantener» crea una sucesora de PayPal, y la prepago se renueva pagándola de nuevo);
     * una sin baja pedida sí cuenta como «se renueva», como cualquier abierta sin marcar, y vacía el resultado como siempre.
     */
    static Optional<MemberSub> keepable(List<MemberSub> open, Instant now) {
        MemberSub found = null;
        for (MemberSub s : open) {
            if (s.source() == MemberSource.PAGOPLUX && cancelRequested(s)) continue;
            if (notStarted(s, now)) return Optional.empty();   // ya hay una sucesora aprobada (o su baja sigue pendiente en PayPal)
            if (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE) continue;
            if (!cancelRequested(s)) return Optional.empty();
            if (s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(now.plus(KEEP_MIN_LEFT))) found = s;
        }
        return Optional.ofNullable(found);
    }

    /** La sucesora aprobada (ACTIVE o PAST_DUE) de la suscripción indicada, si la hay. */
    public Optional<MemberSub> approvedSuccessorOf(MemberSub s) { return approvedSuccessor(s); }

    /**
     * Function: accountSuspended
     *
     * Estado de la cuenta por la API pública de identity, bajo la institución de la fila (app_user tiene RLS).
     */
    private boolean accountSuspended(MemberSub s) {
        return TenantContext.runAs(s.tenantId(), () -> accounts.findById(s.userId()).map(u -> u.status() == UserAccount.UserStatusView.SUSPENDED).orElse(false));
    }

    /**
     * Function: confirmed
     *
     * La baja ya consta en PayPal: se anota bajo el bloqueo y, si no le queda periodo pagado por delante, la fila vence. Solo tras una
     * confirmación de PayPal (cancelación aceptada, o PayPal ya sin cobrar).
     */
    private Outcome confirmed(MemberSub s) {
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            subs.confirmCancel(fresh.id(), Instant.now());
            return endIfNothingPaidAhead(reread(fresh));
        });
    }

    /**
     * Function: endIfNothingPaidAhead
     *
     * Con la baja ya confirmada: una sucesora que nunca cobró se cierra ({@link #closeNotStarted}); sin periodo pagado por delante, la
     * fila vence en el acto (spec §4.1.4, sin gracia) si es PAST_DUE (ya no cobró) o no la cobra PayPal. Una ACTIVE de PayPal cuyo
     * periodo acaba de pasar no vence aquí (Ruling 15, como billing): PayPal pudo cobrar la renovación justo antes de la baja y su venta
     * aún no haber llegado; la vence el repaso ({@link #expireIfDue}) y, si la venta llega después, la reabre
     * {@link #extendForLegitimateSale}. Una PENDING no vence aquí. Bajo el bloqueo de la fila.
     */
    private Outcome endIfNothingPaidAhead(MemberSub fresh) {
        Instant now = Instant.now();
        boolean confirmed = fresh.cancellation() != null && !fresh.cancellation().pending();
        if (!confirmed) return new Outcome(fresh, null);
        if (notStarted(fresh, now)) return closeNotStarted(fresh);
        boolean expirable = fresh.status() == SubscriptionStatus.PAST_DUE || (fresh.status() == SubscriptionStatus.ACTIVE && !chargedByPayPal(fresh));
        return expirable && !periodAhead(fresh, now) ? expireNow(fresh) : new Outcome(fresh, null);
    }

    // ------------------------------------------------------------------ reintento rápido de bajas (tic de billing, bajo su candado de sesión)

    /**
     * Function: retryPendingCancels
     *
     * Reintenta las bajas pendientes de confirmar en PayPal, las más antiguas primero. Por cada una se lee PayPal: si ya no cobra (o
     * no la conoce) se confirma; si sigue cobrando, se pide la baja y se confirma si PayPal la acepta. El fallo de una fila se registra
     * y la pasada sigue con la siguiente. Solo cuentan las caídas de PayPal ({@link PayPalGateway#outage}: sin respuesta, 5xx...): tras
     * {@link #MAX_CONSECUTIVE_PAYPAL_FAILURES} seguidas la pasada se detiene para no sostener el candado compartido del tic y el resto
     * espera al siguiente. Un rechazo propio de una fila (4xx) se registra y se salta sin contar: no bloquea a las más nuevas.
     */
    public void retryPendingCancels() {
        int outages = 0;
        for (MemberSub s : subs.pendingCancels(MAX_CANCEL_RETRIES_PER_TICK)) {
            try {
                retryCancel(s);
                outages = 0;
            } catch (RuntimeException e) {
                if (!PayPalGateway.outage(e)) {   // PayPal rechaza esta fila: se salta sin contar (no bloquea a las demás)
                    log.warn("Reintento de bajas: PayPal rechazó la de la membresía {} ({}); se salta", s.id(), e.getClass().getSimpleName());
                    continue;
                }
                log.warn("Reintento de bajas: membresía {} no procesada ({})", s.id(), e.getClass().getSimpleName());
                if (++outages >= MAX_CONSECUTIVE_PAYPAL_FAILURES) {
                    log.warn("Reintento de bajas: {} fallos seguidos de PayPal; el resto espera al siguiente tic", outages);
                    return;
                }
            }
        }
    }

    /**
     * Function: retryCancel
     *
     * Reintenta una baja pendiente: si PayPal ya no la cobra (o no la conoce) o acepta la baja, se confirma. Si PayPal falla, lanza
     * (el llamador distingue caída de rechazo de la fila). No hace nada si ya no está pendiente.
     */
    private void retryCancel(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        boolean retriable = cur.status().open() || cur.status() == SubscriptionStatus.EXPIRED;   // vencida por un reembolso: PayPal aún cobra
        if (!retriable || cur.cancellation() == null || !cur.cancellation().pending() || !chargedByPayPal(cur)) return;
        PayPalStatus remote = null;
        try {
            remote = PayPalStatus.of(paypal.getSubscription(cur.paypalSubscriptionId()).status());
        } catch (DomainException e) {
            if (!notFound(e)) throw e;
        }
        if (remote != null && !remote.notCharging()) cancelStrict(cur, "Baja pedida");
        emit(confirmed(cur));
    }

    // ------------------------------------------------------------------ repaso (bajo el candado de sesión de billing, sin transacción exterior)

    public void sweep() {
        Instant now = Instant.now();
        Duration grace = grace();
        for (MemberSub s : subs.openForSweep(sweepLimit)) {
            try {
                sweepOne(s, now, grace);
            } catch (RuntimeException e) {
                log.warn("Repaso de membresías: suscripción {} no procesada ({})", s.id(), e.getClass().getSimpleName());
            }
        }
    }

    /** Solo para pruebas: límite de filas por pasada (≥ 1). */
    void sweepLimit(int limit) { this.sweepLimit = Math.max(1, limit); }

    /**
     * Function: sweepOne
     *
     * Cada fila se marca barrida al final, cambie o no y aunque falle: la rotación avanza y ninguna acapara el límite.
     */
    private void sweepOne(MemberSub s, Instant now, Duration grace) {
        try {
            sweepStep(s, now, grace);
        } finally {
            markSwept(s);
        }
    }

    /**
     * Function: markSwept
     *
     * Fuera de toda transacción y de toda llamada a PayPal, ya soltados los bloqueos del paso. Un fallo aquí solo se registra.
     */
    private void markSwept(MemberSub s) {
        try {
            subs.markSwept(s.id());
        } catch (RuntimeException e) {
            log.warn("Repaso de membresías: no se pudo marcar barrida la suscripción {} ({})", s.id(), e.getClass().getSimpleName());
        }
    }

    /** Edad a la que el repaso abandona una PENDING de esa fuente: {@link #PAGOPLUX_PENDING_MAX_AGE} para PagoPlux, {@link #PENDING_MAX_AGE} para el resto. */
    static Duration pendingMaxAge(MemberSource source) { return source == MemberSource.PAGOPLUX ? PAGOPLUX_PENDING_MAX_AGE : PENDING_MAX_AGE; }

    private void sweepStep(MemberSub s, Instant now, Duration grace) {
        // red de seguridad del oyente de TenantStatusChanged; las ya marcadas siguen el curso normal (vencen al fin del periodo)
        boolean unmarkedOrPending = s.status() == SubscriptionStatus.PENDING || !cancelRequested(s);
        if (s.source() == MemberSource.PAYPAL && s.paypalSubscriptionId() != null && unmarkedOrPending && suspended(s.tenantId())) {
            cancelForSuspendedTenant(s);
            return;
        }
        // red de seguridad del oyente de UserStatusChanged: un evento perdido no deja cobrando a quien ya está suspendido
        if (s.source() == MemberSource.PAYPAL && !cancelRequested(s) && accountSuspended(s)) {
            cancelForSuspendedUser(s);
            return;
        }
        if (s.status() == SubscriptionStatus.PENDING) {
            if (s.createdAt().isBefore(now.minus(pendingMaxAge(s.source())))) abandonPending(s);
            else if (s.paypalSubscriptionId() != null) reconcile(s);
            return;
        }
        // relleno (ADR-0121): antes de decidir si vence, las ventas que PayPal cobró y cuyo webhook no llegó entran como si hubiera
        // llegado (asiento en el libro mayor, periodo alargado o reabierto); si PayPal falla, la fila no se procesa en esta pasada
        if (s.source() == MemberSource.PAYPAL && s.paypalSubscriptionId() != null && sales.recover(s.paypalSubscriptionId()) > 0) {
            s = subs.byId(s.id()).orElse(s);
            if (!s.status().open()) return;
        }
        if (isDue(s, now, grace)) {
            expireIfDue(s, grace);
            return;
        }
        if (s.source() == MemberSource.PAGOPLUX) {   // prepago: nada que leer ni cobrar en otro sitio; solo el aviso «termina el…»
            if (s.expiringNotifiedAt() == null && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now.plus(PREPAID_EXPIRING_LEAD))) {
                markExpiring(s);   // el texto lo decide el notificador: recordatorio de renovación, o el de «cancelada» si ya la canceló
            }
            return;
        }
        if (s.source() != MemberSource.PAYPAL) return;
        if (s.cancelAtPeriodEnd() && s.expiringNotifiedAt() == null && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now.plus(EXPIRING_LEAD))) {
            markExpiring(s);
        }
        reconcile(s);   // incluye las marcadas: reintenta su baja si PayPal sigue cobrando
    }

    /**
     * Function: isDue
     *
     * ¿Le toca vencer? PAGOPLUX (prepago) al pasar el fin, marcada o no y sin gracia: lo pagado termina ahí y nadie cobra después; FREE/MANUAL solo
     * si están marcadas y pasó el fin; PAYPAL con la baja pedida al pasar el fin, sin ella al pasar fin + gracia.
     */
    static boolean isDue(MemberSub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null || (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE)) return false;
        if (s.source() == MemberSource.PAGOPLUX) return s.currentPeriodEnd().isBefore(now);
        if (s.source() != MemberSource.PAYPAL) return s.cancelAtPeriodEnd() && s.currentPeriodEnd().isBefore(now);
        if (cancelRequested(s)) return s.currentPeriodEnd().isBefore(now);   // tras la baja no hay gracia (ACTIVE o PAST_DUE)
        return s.currentPeriodEnd().plus(grace).isBefore(now);
    }

    /**
     * Function: expireIfDue
     *
     * Vence si le toca, sin tocar el estado local hasta confirmar en PayPal: sin marca se lee PayPal primero (ACTIVE ⇒ se aplica, estaba
     * renovada; SUSPENDED/CANCELLED/EXPIRED o desconocida ⇒ baja confirmada); con marca, baja confirmada. Sin confirmación, sigue abierta
     * y marcada para que el repaso reintente. Una prepago de PagoPlux nunca llama a PayPal: no hay nada que leer ni que cancelar fuera, y
     * vence directamente (con la baja, si la había, ya confirmada al pedirla).
     */
    public MemberSub expireIfDue(MemberSub s, Duration grace) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!isDue(cur, Instant.now(), grace)) return cur;
        if (cur.source() == MemberSource.PAYPAL && cur.paypalSubscriptionId() != null) {
            if (!cur.cancelAtPeriodEnd()) {
                PayPalGateway.RemoteSubscription remote = null;
                try {
                    remote = paypal.getSubscription(cur.paypalSubscriptionId());
                } catch (DomainException e) {
                    if (!notFound(e)) throw e;
                }
                if (remote != null) {
                    PayPalStatus st = PayPalStatus.of(remote.status());
                    if (st == PayPalStatus.ACTIVE) return apply(cur, remote);
                    if (st != PayPalStatus.SUSPENDED && st != PayPalStatus.CANCELLED && st != PayPalStatus.EXPIRED) return cur;
                }
            }
            boolean alreadyConfirmed = cur.cancellation() != null && !cur.cancellation().pending();
            if (!alreadyConfirmed && !tryCancel(cur, "Membresía vencida")) return keepOpenFlagged(cur);
        }
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            if (!isDue(fresh, Instant.now(), grace)) return new Outcome(fresh, null);
            subs.confirmCancel(fresh.id(), Instant.now());   // solo si tenía la baja pedida y pendiente
            return expireNow(reread(fresh));
        }));
    }

    /**
     * Function: keepOpenFlagged
     *
     * PayPal no confirmó una baja que pidió el sistema: queda abierta, marcada y pendiente (origen PLATFORM si no había petición).
     */
    private MemberSub keepOpenFlagged(MemberSub cur) {
        return write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            if (!fresh.status().open() || cancelRequested(fresh)) return fresh;
            subs.requestCancel(fresh.id(), new Cancellation(Instant.now(), CancelOrigin.PLATFORM, null, null, null, null, null));
            return reread(fresh);
        });
    }

    /**
     * Function: abandonPending
     *
     * PENDING abandonada (de más de 24 h; 48 h la de PagoPlux, {@link #pendingMaxAge}): si PayPal ya la aprobó o cerró, se concilia; si
     * sigue APPROVAL_PENDING o no existe, se cierra aquí sin baja (R12). Una de PagoPlux no tiene nada en PayPal: se cierra directamente.
     * Si entretanto se registró su primer cobro, {@link #closeNow} no la cierra y se devuelve PENDING (R6): la activa la conciliación.
     */
    public MemberSub abandonPending(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (cur.status() != SubscriptionStatus.PENDING) return cur;
        if (cur.source() == MemberSource.PAYPAL && cur.paypalSubscriptionId() != null) {
            PayPalGateway.RemoteSubscription remote = null;
            try {
                remote = paypal.getSubscription(cur.paypalSubscriptionId());
            } catch (DomainException e) {
                if (!notFound(e)) throw e;   // si no se puede leer, no se cierra a ciegas
            }
            if (remote != null && PayPalStatus.of(remote.status()) != PayPalStatus.APPROVAL_PENDING) return apply(cur, remote);
        }
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: suspended
     *
     * Estado de la institución por la API pública de tenancy (membership → tenancy; nunca al revés).
     */
    private boolean suspended(UUID tenantId) {
        return tenants.byId(tenantId).map(t -> t.status() == TenantStatus.SUSPENDED).orElse(false);
    }

    /**
     * Function: cancelForSuspendedTenant
     *
     * Institución suspendida (F2, spec §4.5), fila a fila desde el repaso: sus miembros no llegan al sitio, así que PayPal no debe
     * seguir cobrándoles. Una ACTIVE o PAST_DUE sin baja registra la misma baja que el oyente ({@link #requestCancel} con origen
     * TENANT_SUSPENDED, aviso incluido) y conserva su periodo. Una PENDING se cierra como en el repaso, tras pedir la baja en PayPal
     * fuera de toda transacción (si PayPal no la confirma sigue PENDING y el repaso reintenta). Si ya cobró su primer cobro, {@link #closeNow}
     * no la cierra (R6) y la fila sigue PENDING; pero la baja en PayPal ya se pidió ANTES de esa comprobación y no se deshace.
     *
     * En producción una venta implica que PayPal está ACTIVE: la baja prospera, {@code closeNow} se niega y, mientras la institución
     * siga suspendida, cada repaso repite la baja, la lectura de PayPal y el aviso. La fila acaba cuando una conciliación lee CANCELLED (el
     * aviso {@code BILLING.SUBSCRIPTION.CANCELLED} de esa baja, o el repaso si se reactiva la institución): {@link #remoteEnded} la cierra
     * con la venta acreditada, sin periodo y sin reembolso (el mismo final que antes de la guarda de R6) y deja un aviso con ids para
     * revisarla (límite 5 del ADR 0135). Comprobar {@link #charged} antes de pedir la baja evitaría la repetición, pero cambiaría el
     * comportamiento: queda en el backlog.
     */
    public MemberSub cancelForSuspendedTenant(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open() || !chargedByPayPal(cur)) return cur;
        if (cur.status() != SubscriptionStatus.PENDING) return requestCancel(cur, CancelOrigin.TENANT_SUSPENDED, CancelReason.NONE, null, null);
        if (!tryCancel(cur, "Institución suspendida")) return cur;
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: markExpiring
     *
     * Aviso único «termina el …» de una marcada para terminar; marca y avisa bajo el bloqueo para que dos nodos no lo dupliquen.
     */
    public MemberSub markExpiring(MemberSub s) {
        return emit(write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open() || fresh.expiringNotifiedAt() != null) return new Outcome(fresh, null);
            if (approvedSuccessor(fresh).isPresent()) return new Outcome(fresh, null);   // no termina: la sucesora toma el relevo
            MemberSub u = fresh.withExpiringNotified(Instant.now());
            subs.update(u);
            return new Outcome(u, () -> notifier.expiring(u));
        }));
    }

    // ------------------------------------------------------------------ utilidades

    /**
     * Function: write
     *
     * Transacción corta bajo la institución de la fila (app_user y matrícula tienen RLS; las tablas de cobros son globales).
     */
    private <T> T write(UUID tenantId, Supplier<T> body) {
        return TenantContext.runAs(tenantId, () -> tx.execute(st -> body.get()));
    }

    private MemberSub locked(MemberSub s) {
        subs.lock(s.id());
        return subs.byId(s.id()).orElse(s);
    }

    /** Relee la fila tras {@code requestCancel}/{@code confirmCancel} (que no pasan por el record); dentro de la transacción y bajo el bloqueo. */
    private MemberSub reread(MemberSub s) { return subs.byId(s.id()).orElse(s); }

    /** ¿La cobra PayPal? (de PayPal y con su suscripción creada allí). */
    private static boolean chargedByPayPal(MemberSub s) { return s.source() == MemberSource.PAYPAL && s.paypalSubscriptionId() != null; }

    /** ¿Le queda periodo pagado por delante? */
    private static boolean periodAhead(MemberSub s, Instant now) { return s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(now); }

    /**
     * Function: activateAccount
     *
     * PENDING → ACTIVE de la cuenta del alta pública (sin plaza: PENDING ya cuenta). Una cuenta suspendida por el admin no se toca.
     */
    private void activateAccount(UUID userId) {
        accounts.findById(userId).filter(u -> u.status() == UserAccount.UserStatusView.PENDING)
                .ifPresent(u -> accounts.update(userId, null, null, null, UserAccount.UserStatusView.ACTIVE, null));
    }

    /**
     * Function: cancelStrict
     *
     * Baja en PayPal que propaga el fallo; no es error que ya no cobre (CANCELLED, EXPIRED, APPROVAL_PENDING o desconocida).
     */
    private void cancelStrict(MemberSub s, String reason) {
        if (s.source() != MemberSource.PAYPAL || s.paypalSubscriptionId() == null) return;
        try {
            paypal.cancelSubscription(s.paypalSubscriptionId(), reason);
        } catch (DomainException e) {
            PayPalStatus remote;
            try {
                remote = PayPalStatus.of(paypal.getSubscription(s.paypalSubscriptionId()).status());
            } catch (DomainException again) {
                if (notFound(again)) return;
                throw e;
            }
            if (!remote.notCharging()) throw e;
        }
    }

    private boolean tryCancel(MemberSub s, String reason) {
        try {
            cancelStrict(s, reason);
            return true;
        } catch (DomainException e) {
            log.warn("No se pudo cancelar en PayPal la membresía {}", s.id());
            return false;
        }
    }

    /** ¿Fallo de PayPal (error o sin configurar)? Los únicos que una baja se traga para no responder 502. */
    static boolean paypalUnavailable(DomainException e) { return e.code() == ErrorCode.PAYPAL_ERROR || e.code() == ErrorCode.PAYPAL_NOT_CONFIGURED; }

    private static boolean notFound(DomainException e) { return Integer.valueOf(404).equals(e.properties().get("status")); }

    private static Instant plusMonth(Instant start) { return start.atOffset(ZoneOffset.UTC).plus(Period.ofMonths(1)).toInstant(); }

    private Duration grace() { return Duration.ofDays(terms.graceDays()); }

    private MemberSub emit(Outcome o) {
        if (o.notice() != null) {
            try {
                o.notice().run();
            } catch (RuntimeException e) {
                log.warn("No se pudo emitir el aviso de la membresía {} ({})", o.sub().id(), e.getClass().getSimpleName());
            }
        }
        return o.sub();
    }

    /**
     * Function: changed
     *
     * {@link MembershipChanged} tras el commit (los oyentes leen lo confirmado en una transacción nueva); sin transacción, ya.
     */
    private void changed(MemberSub s) {
        MembershipChanged event = new MembershipChanged(s.tenantId(), s.userId());
        afterCommit(() -> events.publishEvent(event));
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }
}
