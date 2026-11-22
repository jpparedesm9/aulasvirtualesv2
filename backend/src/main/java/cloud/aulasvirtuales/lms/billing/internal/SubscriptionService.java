package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: SubscriptionService
 *
 * Ciclo de vida de la suscripción (spec §6). Las llamadas a PayPal se hacen siempre fuera de la transacción de escritura; cada
 * escritura que toca más de una fila (actualizar la suscripción y retirar la sustituida) va en una sola transacción bajo el
 * bloqueo asesor de la suscripción ({@link SubscriptionStore#lock}), y relee la fila ya bajo el bloqueo: retorno, webhook y repaso
 * pueden conciliar a la vez la misma suscripción sin duplicar la activación ni los avisos. Los avisos salen tras el commit y su
 * fallo no deshace el cambio.
 */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    static final Duration PENDING_REUSE = Duration.ofHours(1);
    /** Suscripciones de PayPal que una institución puede crear por hora (spec §6.1, §13). */
    static final int CHECKOUTS_PER_HOUR = 10;
    /** Bajas pendientes de confirmar en PayPal que se reintentan por pasada del tic rápido. */
    static final int MAX_CANCEL_RETRIES_PER_TICK = 500;
    /** Caídas seguidas de PayPal tras las que se detiene una pasada del tic rápido (no sostiene el candado compartido con PayPal caído). */
    static final int MAX_CONSECUTIVE_PAYPAL_FAILURES = 5;
    /** Un cobro legítimo con la baja pedida es la renovación si se cobró a partir de esta antelación respecto del fin del periodo. */
    static final Duration RENEWAL_WINDOW = Duration.ofDays(15);

    /**
     * Class: Checkout
     *
     * La suscripción creada y el enlace de PayPal en el que la persona la aprueba.
     */
    public record Checkout(UUID subscriptionId, String approveUrl) { }
    /**
     * Class: ChangePreview
     *
     * Lo que supondrá contratar el plan: si es una subida, el crédito que se descuenta en días (0 si se cobra ahora) y cuándo será el
     * primer cobro en PayPal (ahora si es subida sin crédito; fin del periodo vigente si no es subida).
     */
    public record ChangePreview(boolean upgrade, long creditCents, Instant firstChargeAt) { }
    /**
     * Class: Start
     *
     * Inicio del cobro en PayPal (nulo = al aprobar) calculado para un cambio de plan; lo comparten checkout y previsualización.
     */
    private record Start(boolean upgrade, long creditCents, Instant startTime) { }
    /**
     * Class: Overview
     *
     * Lo que ve la institución de su suscripción. {@code pending}: el checkout de PayPal abierto más reciente (aún sin aprobar), sea cual sea su effective_from (spec §6.2, E11).
     * {@code keepAvailable}: se ofrece «Mantener mi plan» ({@link #keep}).
     */
    public record Overview(Entitlement entitlement, Sub current, Sub scheduled, Sub pending, List<PaymentStore.Payment> payments, boolean paypalConfigured, boolean keepAvailable) { }

    /**
     * Class: Outcome
     *
     * Resultado de una escritura: la fila resultante y el aviso (si procede) que se emite después del commit.
     */
    private record Outcome(Sub sub, Runnable notice) { }

    private final SubscriptionStore subs;
    private final BillingPlanStore plans;
    private final PlanCatalogService catalog;
    private final BillingSettings billingSettings;
    private final PaymentStore payments;
    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final EntitlementService entitlements;
    private final BillingNotifier notifier;
    private final TenantLookup tenants;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    SubscriptionService(SubscriptionStore subs, BillingPlanStore plans, PlanCatalogService catalog, BillingSettings billingSettings, PaymentStore payments,
                        PayPalClient paypal, PayPalConfigProvider config, EntitlementService entitlements, BillingNotifier notifier, TenantLookup tenants,
                        ApplicationEventPublisher events, PlatformTransactionManager txManager) {
        this.subs = subs; this.plans = plans; this.catalog = catalog; this.billingSettings = billingSettings; this.payments = payments; this.paypal = paypal; this.config = config;
        this.entitlements = entitlements; this.notifier = notifier; this.tenants = tenants; this.events = events;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: overview
     *
     * Resumen de la suscripción de la institución: derecho vigente, suscripción actual, cambio programado, checkout pendiente, últimos 50
     * pagos y si se ofrece «Mantener mi plan».
     *
     * Parameters:
     *
     *    tenantId - Institución consultada.
     *
     * Returns:
     *
     *    El resumen.
     */
    public Overview overview(UUID tenantId) {
        Instant now = Instant.now();
        Sub current = subs.currentOf(tenantId, now).orElse(null);
        Sub scheduled = subs.scheduledOf(tenantId, now).orElse(null);
        return new Overview(entitlements.current(tenantId), current, scheduled, pendingOf(tenantId).orElse(null), payments.ofTenant(tenantId, 50),
                config.current().configured(), keepAvailable(current, scheduled, now));
    }

    /**
     * Function: pendingOf
     *
     * El checkout abierto (PENDING de PayPal, no marcado para retirarse) más reciente de la institución.
     */
    private Optional<Sub> pendingOf(UUID tenantId) {
        return subs.openOf(tenantId).stream()
                .filter(s -> s.status() == SubscriptionStatus.PENDING && s.source() == SubscriptionSource.PAYPAL && !s.cancelAtPeriodEnd())
                .max(Comparator.comparing(Sub::createdAt));
    }

    // ------------------------------------------------------------------ checkout y retorno (spec §6.1, §6.2)

    /**
     * Function: purchasable
     *
     * Plan contratable (PayPal o prepago con PagoPlux) en el periodo pedido: activo, de pago y con el anual permitido si se pide; si no, 422.
      */
    Plan purchasable(String planCode, SubscriptionPeriod period) {
        Plan plan = catalog.activeByCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE || plan.monthlyPriceCents() == 0) throw new DomainException(ErrorCode.VALIDATION, "planCode: use cancelar para pasar al plan gratuito");
        if (period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        return plan;
    }

    /**
     * Function: previewChange
     *
     * Previsualiza el cambio con el mismo cálculo que fijará el {@code start_time} del checkout.
     */
    public ChangePreview previewChange(UUID tenantId, String planCode, SubscriptionPeriod period) {
        Plan plan = purchasable(planCode, period);
        Instant now = Instant.now();
        Start s = startOf(subs.currentOf(tenantId, now), plan, period, now);
        return new ChangePreview(s.upgrade(), s.creditCents(), s.startTime() != null ? s.startTime() : now);
    }

    /**
     * Cuándo empieza a cobrar PayPal el plan nuevo. Una subida desde una suscripción de PayPal descuenta en días lo que queda de la
     * vigente ({@link UpgradeCredit}): empieza tras esos días, o ahora si no llegan a uno. Una subida desde un cupón o un plan manual no da
     * crédito (no se pagó): se cobra ahora. Lo demás (bajada o cambio de periodo) empieza al fin del periodo vigente, como antes.
     */
    private Start startOf(Optional<Sub> current, Plan plan, SubscriptionPeriod period, Instant now) {
        if (current.isEmpty()) return new Start(false, 0, null);
        Sub cur = current.get();
        Plan curPlan = plans.byId(cur.planId()).orElseThrow();
        if (!isUpgrade(curPlan, plan)) {
            Instant end = cur.currentPeriodEnd();
            return new Start(false, 0, end != null && end.isAfter(now) ? end : null);
        }
        UpgradeCredit credit = creditOf(cur, curPlan, plan, period, now);
        return credit.freeDays() >= 1 ? new Start(true, credit.creditCents(), now.plus(Duration.ofDays(credit.freeDays()))) : new Start(true, 0, null);
    }

    /**
     * Valor no consumido de la vigente en días del plan nuevo. Nada si no es de PayPal, si está en mora (el periodo en curso no se cobró)
     * o si su último cobro se reembolsó.
     */
    private UpgradeCredit creditOf(Sub cur, Plan curPlan, Plan plan, SubscriptionPeriod period, Instant now) {
        if (cur.source() != SubscriptionSource.PAYPAL || cur.status() != SubscriptionStatus.ACTIVE) return UpgradeCredit.NONE;
        if (payments.latestOfSubscription(cur.id()).filter(p -> "REFUNDED".equals(p.status())).isPresent()) return UpgradeCredit.NONE;
        return UpgradeCredit.of(periodPrice(curPlan, cur.period()), periodDays(cur.period()), cur.currentPeriodEnd(), periodPrice(plan, period), periodDays(period), now);
    }

    private long periodPrice(Plan p, SubscriptionPeriod period) {
        return period == SubscriptionPeriod.ANNUAL ? billingSettings.annualPriceCents(p.monthlyPriceCents()) : p.monthlyPriceCents();
    }

    private static int periodDays(SubscriptionPeriod period) { return period == SubscriptionPeriod.ANNUAL ? 365 : 30; }

    /**
     * Function: checkout
     *
     * Abre en PayPal la suscripción de un plan de pago y la guarda como PENDING. Reutiliza el checkout PENDING del mismo plan y periodo
     * creado hace menos de {@code PENDING_REUSE} si PayPal aún da su enlace de aprobación. El primer cobro lo fija {@code startOf}: ahora si
     * es una subida sin crédito, al fin del periodo vigente si no es subida. Tope de {@value #CHECKOUTS_PER_HOUR} suscripciones de PayPal por
     * institución y hora, contadas en la base.
     *
     * Parameters:
     *
     *    tenantId - Institución que contrata.
     *    actor    - Usuario que lo pide.
     *    planCode - Código del plan.
     *    period   - Mensual o anual.
     *
     * Returns:
     *
     *    El id de la suscripción y el enlace de aprobación.
     *
     * Throws:
     *
     *    DomainException - 422 si el plan no es contratable; {@code PAYPAL_NOT_CONFIGURED}; {@code BILLING_STATE} si hay un cambio
     *    programado o un prepago de PagoPlux vigente; {@code RATE_LIMITED} con {@code retryAfterSeconds} al pasar el tope por hora.
     */
    public Checkout checkout(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period) {
        Plan plan = purchasable(planCode, period);
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);

        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        if (hasScheduledChange(open, now)) throw new DomainException(ErrorCode.BILLING_STATE);
        checkPayPalAllowed(open, now);
        Optional<Sub> reusable = open.stream().filter(s -> s.status() == SubscriptionStatus.PENDING && s.planId().equals(plan.id())
                && s.period() == period && s.createdAt().isAfter(now.minus(PENDING_REUSE))).findFirst();
        if (reusable.isPresent()) {
            try {
                PayPalClient.Subscription again = paypal.getSubscription(c, reusable.get().paypalSubscriptionId());
                if (again.approveUrl() != null) return new Checkout(reusable.get().id(), again.approveUrl());
            } catch (DomainException e) {
                log.warn("No se pudo reutilizar la suscripción pendiente {}; se crea otra", reusable.get().id());
            }
        }
        // Límite por institución y hora contando filas (vale entre réplicas); el reuso de arriba no crea nada y no cuenta.
        List<Instant> recent = subs.paypalCreatedLastHour(tenantId, CHECKOUTS_PER_HOUR);
        if (recent.size() >= CHECKOUTS_PER_HOUR) {
            long retry = Math.max(1, Duration.between(now, recent.get(0).plus(Duration.ofHours(1))).toSeconds());
            throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
        }
        Optional<Sub> current = subs.currentOf(tenantId, now);
        Instant startTime = startOf(current, plan, period, now).startTime();
        String hostname = tenants.byId(tenantId).orElseThrow().primaryHostname();
        String base = "https://" + hostname + "/admin/billing";
        String paypalPlanId = catalog.paypalPlanId(c, plan, period);
        PayPalClient.Subscription created = paypal.createSubscription(c, paypalPlanId, tenantId.toString(), startTime, base + "?paypal=return", base + "?paypal=cancel");
        Sub pending = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.PAYPAL, SubscriptionStatus.PENDING, created.id(),
                startTime != null ? startTime : now, null, null, false, null, current.map(Sub::id).orElse(null), null, null, actor, now, now);
        subs.insert(pending);
        return new Checkout(pending.id(), created.approveUrl());
    }

    /**
     * Function: afterReturn
     *
     * Retorno desde PayPal tras aprobar: concilia la suscripción con lo que PayPal informa.
     *
     * Parameters:
     *
     *    tenantId       - Institución del solicitante.
     *    subscriptionId - Suscripción que volvió de PayPal.
     *
     * Returns:
     *
     *    La suscripción conciliada.
     *
     * Throws:
     *
     *    DomainException - 404 si no existe o es de otra institución.
     */
    public Sub afterReturn(UUID tenantId, UUID subscriptionId) {
        Sub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return reconcile(s);
    }

    // ------------------------------------------------------------------ conciliación (spec §6.3)

    /**
     * Function: reconcile
     *
     * Lee PayPal y aplica el estado. Idempotente: llamarla dos veces no cambia nada la segunda. Solo las suscripciones de origen PayPal
     * se concilian; las demás se devuelven tal cual.
     *
     * Parameters:
     *
     *    s - La suscripción local.
     *
     * Returns:
     *
     *    La fila resultante.
     */
    public Sub reconcile(Sub s) {
        // Una fila terminal también se lee: si PayPal la tiene ACTIVE o SUSPENDED cobra sin derecho y hay que darla de baja allí.
        if (s.source() != SubscriptionSource.PAYPAL) return s;
        PayPalClient.Subscription remote = paypal.getSubscription(config.current(), s.paypalSubscriptionId());
        return apply(s, remote);
    }

    /**
     * Function: apply
     *
     * Aplica el estado remoto: ACTIVE activa o renueva, SUSPENDED pasa a PAST_DUE, CANCELLED o EXPIRED cierran el periodo; una fila
     * «varada» que PayPal aún tiene ACTIVE o SUSPENDED se da de baja allí. Los avisos salen tras el commit.
     */
    Sub apply(Sub s, PayPalClient.Subscription remote) {
        String status = remote.status() == null ? "" : remote.status();
        Sub cur = subs.byId(s.id()).orElse(s);
        // «Varada»: terminal aquí, o PENDING marcada para baja porque PayPal no pudo cancelarla al sustituirla.
        boolean stranded = !cur.status().open() || (cur.status() == SubscriptionStatus.PENDING && cur.cancelAtPeriodEnd());
        if (stranded && ("ACTIVE".equals(status) || "SUSPENDED".equals(status))) return retireStranded(cur);
        // PENDING marcada para retirarse que PayPal aún tiene sin aprobar: no cobra y PayPal no admite cancelarla, se cierra aquí
        if (stranded && cur.status().open() && "APPROVAL_PENDING".equals(status)) return closePending(cur);
        Outcome o = switch (status) {
            case "ACTIVE" -> activate(s, remote);
            case "SUSPENDED" -> tx.execute(st -> pastDue(s));
            case "CANCELLED", "EXPIRED" -> tx.execute(st -> remoteEnded(s));
            default -> new Outcome(subs.byId(s.id()).orElse(s), null);   // APPROVAL_PENDING y desconocidos: sigue como está
        };
        return emit(o);
    }

    /**
     * Function: retireStranded
     *
     * Vigente en PayPal pero no aquí: se da de baja allí (mejor esfuerzo, registrado). Una PENDING marcada se cierra solo si PayPal confirma.
      */
    private Sub retireStranded(Sub cur) {
        log.warn("La suscripción {} no está vigente aquí pero PayPal la tiene activa: se cancela en PayPal", cur.id());
        boolean ok = tryCancel(cur, "Suscripción no vigente");
        if (!ok || !cur.status().open()) return cur;
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            if (fresh.status() != SubscriptionStatus.PENDING) return fresh;
            Sub u = fresh.with(SubscriptionStatus.CANCELLED, null, null, true);
            subs.update(u);
            changed(u.tenantId());
            return u;
        });
    }

    private Outcome activate(Sub s, PayPalClient.Subscription remote) {
        // Efectos en PayPal antes de la transacción de escritura, para no sostener el bloqueo mientras esperamos a PayPal.
        Sub pre = subs.byId(s.id()).orElse(s);
        if (!pre.status().open()) return new Outcome(pre, null);
        boolean first = pre.status() == SubscriptionStatus.PENDING;
        // Qué otras suscripciones abiertas de la institución se dieron de baja en PayPal (id → confirmado). Solo se marca CANCELLED
        // localmente lo confirmado; lo demás queda abierto con cancel_at_period_end y lo reintenta la conciliación.
        Map<UUID, Boolean> cancelled = new HashMap<>();
        boolean retried = false;
        if (first) {
            for (Sub o : subs.openOf(pre.tenantId())) {
                if (!o.id().equals(pre.id()) && o.source() == SubscriptionSource.PAYPAL) cancelled.put(o.id(), tryCancel(o, "Cambio de plan"));
            }
        } else if (pre.cancelAtPeriodEnd() && pre.source() == SubscriptionSource.PAYPAL) {
            retried = tryCancel(pre, "Cancelación pendiente");   // marcada para terminar pero PayPal sigue cobrando: reintenta la baja
        }
        boolean cancelledNow = retried;
        return tx.execute(st -> {
            // orden de bloqueo: institución, la nueva, la sustituida y las demás por id (igual que cancel y grantManual)
            if (first) subs.lockTenant(pre.tenantId());
            Sub locked = locked(s);
            if (!locked.status().open()) return new Outcome(locked, null);
            Instant now = Instant.now();
            if (cancelledNow) subs.confirmCancel(locked.id(), now);   // solo si tenía la baja pedida y pendiente
            Sub fresh = cancelledNow ? reread(locked) : locked;
            if (!first && cancelledNow && fresh.effectiveFrom().isAfter(now)) {   // programada que nunca rigió y PayPal ya no cobra
                Sub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
                subs.update(u);
                changed(u.tenantId());
                return new Outcome(u, null);
            }
            boolean isFirst = fresh.status() == SubscriptionStatus.PENDING;
            Instant start;
            Instant end;
            if (!isFirst && periodFrozenByCancel(fresh)) {   // PayPal informa el próximo cobro, que no debe ocurrir: el periodo no se mueve
                start = fresh.currentPeriodStart();
                end = fresh.currentPeriodEnd();
            } else {
                start = remote.startTime() != null ? remote.startTime() : (fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now);
                // Inicio futuro (subida con crédito o cambio programado): aún no se ha cobrado nada, así que el periodo termina en el primer
                // cobro, diga lo que diga PayPal. Si el periodo se alargara (p. ej. a inicio + periodo, cuando falta next_billing_time), cancelar
                // justo después conservaría el plan un periodo sin pagar y una segunda subida acreditaría esos días.
                end = start.isAfter(now) ? start
                        : remote.nextBillingTime() != null ? remote.nextBillingTime() : plus(start, fresh.period());
            }
            Sub updated = fresh.with(SubscriptionStatus.ACTIVE, start, end, !isFirst && fresh.cancelAtPeriodEnd());
            if (isFirst) updated = activateFirstTime(updated, now, cancelled);
            subs.update(updated);
            changed(updated.tenantId());
            Sub done = updated;
            // Una bajada o una continuación aprobada aún no rige: «ya está en el plan…» se avisa cuando tome el relevo (expireNow).
            boolean inForceNow = !done.effectiveFrom().isAfter(now);
            return new Outcome(done, isFirst && inForceNow ? () -> notifier.activated(done) : null);
        });
    }

    /**
     * Primera activación: fija effective_from (subida = ahora; bajada o cambio de periodo = fin del periodo de la sustituida), retira la
     * sustituida y toda otra suscripción abierta de la institución (programadas y PENDING sobrantes: de lo contrario cobrarían a la vez).
     * Una sustituida o sobrante se marca CANCELLED solo si PayPal confirmó su baja; si no, sigue abierta con cancel_at_period_end y la
     * baja registrada (origen PLATFORM, pendiente: la reintenta el tic rápido).
     */
    private Sub activateFirstTime(Sub s, Instant now, Map<UUID, Boolean> cancelled) {
        Optional<Sub> replaced = Optional.ofNullable(s.replacesId()).flatMap(this::lockedById).filter(r -> r.status().open());
        for (Sub other : subs.openOf(s.tenantId()).stream().sorted(Comparator.comparing(Sub::id)).toList()) {
            if (other.id().equals(s.id()) || replaced.map(r -> r.id().equals(other.id())).orElse(false)) continue;
            lockedById(other.id()).filter(f -> f.status().open()).ifPresent(f -> {
                boolean ok = f.source() != SubscriptionSource.PAYPAL || Boolean.TRUE.equals(cancelled.get(f.id()));
                subs.update(f.with(ok ? SubscriptionStatus.CANCELLED : f.status(), f.currentPeriodStart(), f.currentPeriodEnd(), true));
                if (!ok) requestPlatformCancel(f, now);
            });
        }
        if (replaced.isEmpty()) return s.withEffectiveFrom(now);
        Sub old = replaced.get();
        boolean upgrade = isUpgrade(plans.byId(old.planId()).orElseThrow(), plans.byId(s.planId()).orElseThrow());
        Instant from = upgrade || old.currentPeriodEnd() == null || !old.currentPeriodEnd().isAfter(now) ? now : old.currentPeriodEnd();
        boolean confirmed = old.source() != SubscriptionSource.PAYPAL || Boolean.TRUE.equals(cancelled.get(old.id()));
        boolean immediately = (from.equals(now) || old.status() == SubscriptionStatus.PENDING) && confirmed;
        subs.update(old.with(immediately ? SubscriptionStatus.CANCELLED : old.status(), old.currentPeriodStart(), old.currentPeriodEnd(), true));
        if (!confirmed) requestPlatformCancel(old, now);
        return s.withEffectiveFrom(from);
    }

    /**
     * Retirada que PayPal no confirmó al activar otra: además de la marca, la baja queda registrada (origen PLATFORM, pendiente) si no la
     * tenía, para que la reintente el tic rápido y un cobro posterior sea tardío (se reembolsa). Una ya pedida no se pisa.
     */
    private void requestPlatformCancel(Sub s, Instant now) {
        subs.requestCancel(s.id(), new Cancellation(now, CancelOrigin.PLATFORM, null, null, null, null, null));
    }

    /**
     * Function: isUpgrade
     *
     * Mantener el mismo plan nunca es subida (ni da crédito), tenga o no tope de usuarios (spec §4.3).
      */
    static boolean isUpgrade(Plan from, Plan to) {
        if (from.id().equals(to.id())) return false;
        if (to.kind() == PlanKind.COMMUNITY) return from.kind() != PlanKind.COMMUNITY;
        if (from.kind() == PlanKind.COMMUNITY) return false;
        return to.maxUsers() == null || (from.maxUsers() != null && to.maxUsers() > from.maxUsers());
    }

    static Instant plus(Instant start, SubscriptionPeriod period) {
        return start.atOffset(ZoneOffset.UTC).plus(period == SubscriptionPeriod.ANNUAL ? java.time.Period.ofYears(1) : java.time.Period.ofMonths(1)).toInstant();
    }

    /**
     * Function: remoteEnded
     *
     * PayPal canceló o venció la suscripción: con periodo pagado por delante conserva el derecho hasta su fin; si no, vence. Dentro de una transacción.
      */
    private Outcome remoteEnded(Sub s) {
        Sub fresh = locked(s);
        if (!fresh.status().open()) return new Outcome(fresh, null);
        Instant now = Instant.now();
        if (fresh.status() == SubscriptionStatus.PENDING) {
            Sub u = fresh.with(SubscriptionStatus.CANCELLED, null, null, false);
            subs.update(u);
            changed(u.tenantId());
            return new Outcome(u, null);
        }
        // la baja consta en PayPal: sin baja pedida se registra con origen PAYPAL ya confirmada; con la baja pendiente, se confirma
        boolean first = !cancelRequested(fresh) && subs.requestCancel(fresh.id(), new Cancellation(now, CancelOrigin.PAYPAL, null, null, null, null, now));
        if (!first) subs.confirmCancel(fresh.id(), now);
        Sub u = reread(fresh);
        if (periodAhead(u, now)) {
            if (!first) return new Outcome(u, null);
            changed(u.tenantId());
            // «plan cancelado» solo si rige y está al día: si PayPal se rindió tras cobros fallidos, avisa el vencimiento (spec §4.8)
            boolean inForce = u.status() == SubscriptionStatus.ACTIVE && !u.effectiveFrom().isAfter(now);
            return new Outcome(u, inForce ? () -> notifier.cancelled(u) : null);
        }
        return expireNow(u);
    }

    /**
     * Regla de la baja al conciliar: con la baja pedida, el periodo de la fila no se mueve aunque PayPal informe otro (lo pagado
     * termina donde estaba). La única excepción, un cobro legítimo ejecutado antes de la petición, no pasa por aquí: lo extiende
     * {@link #extendForLegitimateSale} con la venta, en la misma transacción que la registra.
     */
    private static boolean periodFrozenByCancel(Sub fresh) {
        return cancelRequested(fresh) && fresh.currentPeriodEnd() != null;
    }

    /**
     * Function: extendForLegitimateSale
     *
     * Cobro legítimo con la baja pedida (dentro de la transacción del cobro, bajo el bloqueo de la fila y solo si la venta se registró
     * ahora; los tardíos nunca llegan aquí): un cobro que se conserva siempre da su periodo, sea cual sea el orden de la baja, su
     * confirmación, el repaso y la venta. Si es la renovación (cobrada en los últimos {@link #RENEWAL_WINDOW} del periodo o después de su
     * fin), el periodo pasa a ser {@code [fin, fin + periodo]}, como lo haría PayPal desde su fecha de cobro (con la baja ya confirmada
     * PayPal responde CANCELLED y no da el próximo cobro). Uno anterior ya está reflejado en el periodo y no lo mueve.
     *
     * ACTIVE o PAST_DUE: se alarga sin más. EXPIRED con la baja confirmada (vencida porque se canceló, p. ej. por el repaso al pasar el
     * fin antes de que llegara la venta): se reabre ACTIVE, aún marcada, con el periodo nuevo, solo si ese periodo sigue por delante; una
     * fila vencida hace tiempo (el periodo que pagaría ya terminó) no se reabre. La baja sigue pedida y vale para el fin del periodo nuevo.
     */
    void extendForLegitimateSale(Sub fresh, Instant paidAt) {
        Instant end = fresh.currentPeriodEnd();
        if (!cancelRequested(fresh) || end == null || paidAt.isBefore(end.minus(RENEWAL_WINDOW))) return;
        Instant newEnd = plus(end, fresh.period());
        SubscriptionStatus status = fresh.status();
        if (status == SubscriptionStatus.EXPIRED) {
            boolean expiredByCancel = fresh.cancellation() != null && !fresh.cancellation().pending();
            if (!expiredByCancel || !newEnd.isAfter(Instant.now())) return;
            status = SubscriptionStatus.ACTIVE;
            log.warn("Venta legítima de la suscripción {} vencida tras su baja: se reabre hasta {}", fresh.id(), newEnd);
        } else if (status != SubscriptionStatus.ACTIVE && status != SubscriptionStatus.PAST_DUE) {
            return;
        }
        subs.update(fresh.with(status, end, newEnd, true));
        changed(fresh.tenantId());
    }

    /**
     * Function: retryRequestedCancel
     *
     * Tras un cobro tardío (spec §4.1.3): PayPal acaba de cobrar, así que se le vuelve a pedir la baja (fuera de toda transacción),
     * esté la fila como esté (si ya no cobra, {@link #cancelStrict} lo da por bueno). Si la acepta y la baja estaba pendiente, se anota
     * confirmada bajo el bloqueo. No toca el estado ni el periodo. Sin confirmación queda como estaba.
     */
    public Sub retryRequestedCancel(Sub s) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (cur.source() != SubscriptionSource.PAYPAL || !tryCancel(cur, "Baja pedida")) return cur;
        if (cur.cancellation() == null || !cur.cancellation().pending()) return cur;
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            subs.confirmCancel(fresh.id(), Instant.now());
            return subs.byId(fresh.id()).orElse(fresh);
        });
    }

    // ------------------------------------------------------------------ reintento rápido de bajas (tic de billing, bajo su candado de sesión)

    /**
     * Function: retryPendingCancels
     *
     * Reintenta las bajas de plan pendientes de confirmar en PayPal, las más antiguas primero (como las de las membresías). Por cada una
     * se lee PayPal: si ya no cobra (o no la conoce) se confirma; si sigue cobrando, se pide la baja y se confirma si PayPal la acepta.
     * Solo cuentan las caídas de PayPal ({@link PayPalGateway#outage}): tras {@link #MAX_CONSECUTIVE_PAYPAL_FAILURES} seguidas la
     * pasada se detiene y el resto espera al siguiente tic. Un rechazo propio de una fila (4xx) se registra y se salta sin contar.
     */
    public void retryPendingCancels() {
        int outages = 0;
        for (Sub s : subs.pendingCancels(MAX_CANCEL_RETRIES_PER_TICK)) {
            try {
                retryCancel(s);
                outages = 0;
            } catch (RuntimeException e) {
                if (!PayPalGateway.outage(e)) {
                    log.warn("Reintento de bajas: PayPal rechazó la del plan {} ({}); se salta", s.id(), e.getClass().getSimpleName());
                    continue;
                }
                log.warn("Reintento de bajas: plan {} no procesado ({})", s.id(), e.getClass().getSimpleName());
                if (++outages >= MAX_CONSECUTIVE_PAYPAL_FAILURES) {
                    log.warn("Reintento de bajas de planes: {} fallos seguidos de PayPal; el resto espera al siguiente tic", outages);
                    return;
                }
            }
        }
    }

    /**
     * Function: retryCancel
     *
     * Reintenta una baja pendiente; si PayPal falla, lanza (el llamador distingue caída de rechazo). No hace nada si ya no está pendiente.
      */
    private void retryCancel(Sub s) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open() || cur.cancellation() == null || !cur.cancellation().pending() || !chargedByPayPal(cur)) return;
        PayPalStatus remote = null;
        try {
            remote = PayPalStatus.of(paypal.getSubscription(config.current(), cur.paypalSubscriptionId()).status());
        } catch (DomainException e) {
            if (!notFound(e)) throw e;
        }
        if (remote != null && !remote.notCharging()) cancelStrict(cur, "Baja pedida");
        emit(confirmed(cur));
    }

    /**
     * Function: markPastDue
     *
     * Pasa una suscripción ACTIVE a PAST_DUE (pago fallido o suspendida en PayPal) y avisa del fallo tras el commit. Si no estaba ACTIVE no
     * cambia nada. El derecho se conserva durante la gracia ({@code billing.grace_days}).
     */
    public Sub markPastDue(Sub s) { return emit(tx.execute(st -> pastDue(s))); }

    private Outcome pastDue(Sub s) {
        Sub fresh = locked(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return new Outcome(fresh, null);
        Sub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        return new Outcome(u, () -> notifier.paymentFailed(u));
    }

    /**
     * Function: expire
     *
     * Vence la suscripción si sigue abierta, bajo el bloqueo de la fila; ver {@link #expireNow}.
     */
    public Sub expire(Sub s) {
        return emit(tx.execute(st -> {
            Sub fresh = locked(s);
            return fresh.status().open() ? expireNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: expireNow
     *
     * Vence la fila (ya bajo su bloqueo). El aviso depende de lo que rija después: si otra suscripción ya rige (bajada o continuación
     * tras un cupón), la institución no pasa al plan gratuito; se avisa de la que toma el relevo si empezó justo al terminar esta (en una
     * subida ya se avisó al aprobarla) y nunca «pasó al plan gratuito».
     */
    private Outcome expireNow(Sub fresh) {
        Sub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        if (fresh.status() == SubscriptionStatus.PENDING) return new Outcome(u, null);
        Optional<Sub> successor = subs.currentOf(u.tenantId(), Instant.now()).filter(n -> !n.id().equals(u.id()));
        if (successor.isEmpty()) return new Outcome(u, () -> notifier.expired(u));
        Sub next = successor.get();
        boolean tookOver = u.currentPeriodEnd() != null && !next.effectiveFrom().isBefore(u.currentPeriodEnd());
        return new Outcome(u, tookOver ? () -> notifier.activated(next) : null);
    }

    // ------------------------------------------------------------------ cancelar (spec §6.4, §4.1, §4.6) y manual (spec §6.6)

    /**
     * Function: cancelRequested
     *
     * ¿Tiene la baja pedida? También las marcadas sin datos de la baja: las sustituidas por un cambio de plan y las marcadas antes de que
     * se registrara la baja (origen desconocido).
     */
    static boolean cancelRequested(Sub s) { return s.cancelAtPeriodEnd() || s.cancellation() != null; }

    /**
     * Function: cancel
     *
     * «Cancelar plan» de la institución (origen SELF, motivo opcional): ver {@link #requestCancel}. Nunca falla porque PayPal falle.
     * 409 BILLING_STATE si no queda nada que cancelar (plan gratuito o ya cancelado).
     */
    public void cancel(UUID tenantId, UUID actor, CancelReason reason) {
        if (!requestCancel(tenantId, CancelOrigin.SELF, reason == null ? CancelReason.NONE : reason, actor)) {
            throw new DomainException(ErrorCode.BILLING_STATE);
        }
    }

    /**
     * Function: cancelForSuspension
     *
     * Institución suspendida (spec §4.5): la misma baja con origen TENANT_SUSPENDED, sin motivo ni el aviso «plan cancelado». El plan
     * pagado se conserva hasta su fin y el cobro no se reanuda solo. Nunca lanza: lo que PayPal no confirme lo reintenta el tic rápido.
     */
    public void cancelForSuspension(UUID tenantId) {
        try {
            requestCancel(tenantId, CancelOrigin.TENANT_SUSPENDED, CancelReason.NONE, null);
        } catch (RuntimeException e) {
            log.warn("Institución suspendida: no se pudo cortar el cobro del plan de {} ({})", tenantId, e.getClass().getSimpleName());
        }
    }

    /**
     * Function: requestCancel
     *
     * Baja con la intención primero (spec §4.1). La vigente sin baja pedida la registra (origen, motivo, quién; pendiente si la cobra
     * PayPal, confirmada si no) en una transacción corta bajo el bloqueo de la institución y de la fila; después, fuera de toda
     * transacción, se pide a PayPal la baja de esa y de lo que aún no rige (cambio programado y checkouts PENDING), sin lanzar si
     * falla. Por último, bajo los mismos bloqueos, se cierra lo que aún no rige y PayPal confirmó, se deja abierto y marcado lo demás
     * (lo reintenta el repaso), se anota confirmada la baja de la vigente si PayPal la aceptó y, sin periodo pagado por delante, vence.
     * Si PayPal no la confirma, queda pendiente y la reintenta {@link #retryPendingCancels}. El aviso «plan cancelado» sale tras el
     * commit, una sola vez y solo con origen SELF. {@code false} si no había nada que cancelar.
     */
    private boolean requestCancel(UUID tenantId, CancelOrigin origin, CancelReason reason, UUID actor) {
        Instant now = Instant.now();
        // Lo que aún no rige se cierra: el cambio programado (ACTIVE futura) y todo checkout PENDING, tenga o no effective_from futuro.
        List<Sub> notYet = subs.openOf(tenantId).stream()
                .filter(s -> s.status() == SubscriptionStatus.PENDING || (s.status() == SubscriptionStatus.ACTIVE && s.effectiveFrom().isAfter(now)))
                .sorted(Comparator.comparing(Sub::id)).toList();
        // La vigente se registra si no tiene la baja pedida o, si hay algo que aún no rige que cerrar, si está marcada sin datos de la baja
        // (la sustituida por un cambio programado): con el cambio cerrado, esta baja es la de la institución y lleva su motivo y su aviso.
        boolean recordFlagged = !notYet.isEmpty();
        Optional<Sub> ending = subs.currentOf(tenantId, now).filter(s -> recordable(s, recordFlagged));
        if (notYet.isEmpty() && ending.isEmpty()) return false;
        Optional<Sub> requested = ending.isEmpty() ? Optional.empty() : tx.execute(st -> {
            subs.lockTenant(tenantId);
            Sub fresh = locked(ending.get());
            if (!fresh.status().open() || !recordable(fresh, recordFlagged)) return Optional.<Sub>empty();   // otra petición se adelantó
            boolean atPayPal = chargedByPayPal(fresh);
            subs.requestCancel(fresh.id(), new Cancellation(now, origin, reason.code(), reason.text(), actor, null, atPayPal ? null : now));
            changed(tenantId);
            return Optional.of(reread(fresh));
        });
        if (notYet.isEmpty() && requested.isEmpty()) return false;
        // Qué pendientes quedaron confirmadas como «no cobran» en PayPal; las que no, se dejan abiertas y marcadas para que el repaso las dé
        // de baja (una aprobada que PayPal no dejó cancelar seguiría cobrando si se cerrara a ciegas).
        Set<UUID> settled = new HashSet<>();
        for (Sub s : notYet) if (tryCancel(s, "Cancelación del plan")) settled.add(s.id());
        boolean stopped = requested.filter(SubscriptionService::chargedByPayPal).map(s -> tryCancel(s, "Cancelación del plan")).orElse(false);
        // bajo el bloqueo de la institución: primero las que aún no rigen (por id) y después la vigente
        Optional<Outcome> ended = tx.execute(st -> {
            subs.lockTenant(tenantId);
            closeNotYet(notYet, settled, new Cancellation(Instant.now(), origin, reason.code(), reason.text(), actor, null, null));
            Optional<Outcome> o = requested.map(r -> {
                Sub fresh = locked(r);
                if (stopped) subs.confirmCancel(fresh.id(), Instant.now());
                return endIfNothingPaidAhead(reread(fresh));
            });
            changed(tenantId);
            return o;
        });
        ended.ifPresent(o -> {
            Sub s = emit(o);
            if (origin == CancelOrigin.SELF && s.status().open() && periodAhead(s, Instant.now())) emit(new Outcome(s, () -> notifier.cancelled(s)));
        });
        return true;
    }

    /** ¿Se puede registrar la baja en la fila? Sin baja pedida, o marcada sin datos de la baja si {@code flagged}. */
    private static boolean recordable(Sub s, boolean flagged) {
        return !cancelRequested(s) || (flagged && s.cancellation() == null);
    }

    /**
     * Cierra lo que aún no rige y PayPal confirmó que no cobra; lo demás queda abierto, marcado y con la baja registrada ({@code pending},
     * del mismo origen que la acción) si aún no la tenía: así entra en el tic rápido, que la confirma y la cierra, y un cobro posterior
     * es tardío. Bajo el bloqueo de la institución.
     */
    private void closeNotYet(List<Sub> notYet, Set<UUID> settled, Cancellation pending) {
        for (Sub s : notYet) {
            Sub fresh = locked(s);
            if (!fresh.status().open()) continue;
            // Una que era PENDING y entretanto se activó (la aprobaron y el webhook llegó) ya puede cobrar: no se cierra sin baja en PayPal.
            boolean closable = settled.contains(s.id()) && (s.status() != SubscriptionStatus.PENDING || fresh.status() == SubscriptionStatus.PENDING);
            if (closable) subs.update(fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true));
            else subs.requestCancel(fresh.id(), pending);   // marca y registra; una ya pedida no se pisa
        }
    }

    /**
     * Con la baja ya confirmada y sin periodo pagado por delante, la fila vence en el acto (spec §4.1.4, sin gracia): una PAST_DUE (ya no
     * cobró) o una que no cobra PayPal. Una ACTIVE de PayPal cuyo periodo acaba de pasar no vence aquí: PayPal pudo cobrar la renovación
     * justo antes de la baja y su venta aún no haber llegado; la vence el repaso ({@link #expireIfDue}) y, si la venta llega después, la
     * reabre {@link #extendForLegitimateSale}. Bajo el bloqueo de la fila.
     */
    private Outcome endIfNothingPaidAhead(Sub fresh) {
        boolean expirable = fresh.status() == SubscriptionStatus.PAST_DUE || (fresh.status() == SubscriptionStatus.ACTIVE && !chargedByPayPal(fresh));
        boolean confirmed = fresh.cancellation() != null && !fresh.cancellation().pending();
        return expirable && confirmed && !periodAhead(fresh, Instant.now()) ? expireNow(fresh) : new Outcome(fresh, null);
    }

    /**
     * La baja ya consta en PayPal: se anota bajo el bloqueo. Lo que aún no rige (un checkout PENDING o un cambio programado, ACTIVE con
     * effective_from futuro) se cierra CANCELLED, como en {@link #activate}: nunca rigió y PayPal ya no lo cobra. Lo demás vence si no le
     * queda periodo pagado por delante. Solo tras una confirmación de PayPal (cancelación aceptada, o PayPal ya sin cobrar).
     */
    private Outcome confirmed(Sub s) {
        return tx.execute(st -> {
            Sub fresh = locked(s);
            Instant now = Instant.now();
            subs.confirmCancel(fresh.id(), now);
            Sub r = reread(fresh);
            if (r.status().open() && (r.status() == SubscriptionStatus.PENDING || r.effectiveFrom().isAfter(now))) {
                Sub u = r.with(SubscriptionStatus.CANCELLED, r.currentPeriodStart(), r.currentPeriodEnd(), true);
                subs.update(u);
                changed(u.tenantId());
                return new Outcome(u, null);
            }
            return endIfNothingPaidAhead(r);
        });
    }

    // ------------------------------------------------------------------ «Mantener mi plan» (spec §4.3, último párrafo)

    /**
     * Function: keep
     *
     * Contrata de nuevo el plan cancelado (mismo plan y periodicidad) con el primer cobro al fin del periodo ya pagado: es un checkout
     * normal que no es subida ({@link #isUpgrade} con el mismo plan es falso), así que no da crédito y empieza en {@code current_period_end}.
     * 409 BILLING_STATE si la vigente no tiene la baja pedida, no es de PayPal, no le quedan días pagados, ya hay un cambio programado
     * o el plan ya no se puede contratar.
     */
    public Checkout keep(UUID tenantId, UUID actor) {
        Instant now = Instant.now();
        Sub cur = subs.currentOf(tenantId, now).filter(s -> keepable(s, now)).orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));
        if (subs.scheduledOf(tenantId, now).isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);
        Plan plan = repurchasable(cur).orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));
        return checkout(tenantId, actor, plan.code(), cur.period());
    }

    /** ¿Se ofrece «Mantener mi plan»? Las mismas condiciones que {@link #keep}. */
    private boolean keepAvailable(Sub current, Sub scheduled, Instant now) {
        return current != null && scheduled == null && keepable(current, now) && repurchasable(current).isPresent();
    }

    /** De PayPal, con la baja pedida y con días pagados por delante. */
    private static boolean keepable(Sub s, Instant now) {
        return s.source() == SubscriptionSource.PAYPAL && cancelRequested(s) && periodAhead(s, now);
    }

    /** El plan de la suscripción si aún se puede contratar por PayPal en su periodicidad. */
    private Optional<Plan> repurchasable(Sub s) {
        return plans.byId(s.planId()).flatMap(p -> catalog.activeByCode(p.code()))
                .filter(p -> p.kind() != PlanKind.FREE && p.monthlyPriceCents() > 0 && (s.period() != SubscriptionPeriod.ANNUAL || p.annualAllowed()));
    }

    /**
     * Function: grantManual
     *
     * Concesión manual del portal: crea una suscripción MANUAL ACTIVE hasta {@code periodEnd} y cancela (en PayPal y aquí) todo lo abierto.
     * Si PayPal falla al cancelar, no se concede nada. Aviso de activación tras el commit.
     *
     * Parameters:
     *
     *    tenantId  - Institución que recibe el plan.
     *    actor     - Superadministrador que lo concede.
     *    planCode  - Plan de pago activo (no el gratuito).
     *    period    - Mensual o anual; el anual exige que el plan lo permita.
     *    periodEnd - Fin del periodo, futuro.
     *    note      - Nota interna.
     *
     * Returns:
     *
     *    La suscripción concedida.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} con el campo ({@code planCode}, {@code period} o {@code periodEnd}).
     */
    public Sub grantManual(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period, Instant periodEnd, String note) {
        Plan plan = plans.byCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE || !plan.active()) throw new DomainException(ErrorCode.VALIDATION, "planCode");
        if (period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        if (periodEnd == null || !periodEnd.isAfter(Instant.now())) throw new DomainException(ErrorCode.VALIDATION, "periodEnd");
        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        open.forEach(o -> cancelRemote(o, "Suscripción manual del portal"));   // si PayPal falla, no se concede nada
        Sub granted = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.MANUAL, SubscriptionStatus.ACTIVE, null, now, now, periodEnd, false,
                null, null, null, note, actor, now, now);
        tx.executeWithoutResult(st -> {
            subs.lockTenant(tenantId);
            for (Sub o : open) {
                Sub fresh = locked(o);
                if (fresh.status().open()) subs.update(fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true));
            }
            subs.insert(granted);
            changed(tenantId);
        });
        emit(new Outcome(granted, () -> notifier.activated(granted)));
        return granted;
    }

    // ------------------------------------------------------------------ prepago con PagoPlux (spec 2026-11-18 §4.6 PLAN)

    /**
     * Function: checkPrepaidAllowed
     *
     * Reglas del prepago frente a lo abierto de la institución: una de PayPal vigente o ya aprobada (ACTIVE, PAST_DUE o programada) ⇒ 409
     * BILLING_STATE, la institución la cancela antes; una PAGOPLUX de otro plan ⇒ 409 (Plan 1: el superadministrador concede a mano). Un
     * checkout de PayPal aún PENDING no cobra y no bloquea: se cierra al asentar el pago. Sin efectos.
     */
    static void checkPrepaidAllowed(List<Sub> open, Plan plan) {
        if (prepaidBlock(open, plan).isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);
    }

    /**
     * Constants: Motivos de prepaidBlock
     *
     *    PAYPAL_ACTIVE       - Hay una suscripción de PayPal vigente o aprobada.
     *    PAGOPLUX_OTHER_PLAN - Hay un prepago de PagoPlux de otro plan.
     */
    static final String PAYPAL_ACTIVE = "PAYPAL_ACTIVE";
    static final String PAGOPLUX_OTHER_PLAN = "PAGOPLUX_OTHER_PLAN";

    /**
     * Function: prepaidBlock
     *
     * Por qué {@link #checkPrepaidAllowed} rechazaría el prepago de {@code plan} ({@value #PAYPAL_ACTIVE} o {@value #PAGOPLUX_OTHER_PLAN}); vacío si no. Sin efectos.
      */
    static Optional<String> prepaidBlock(List<Sub> open, Plan plan) {
        for (Sub s : open) {
            if (!s.status().open()) continue;
            if (s.source() == SubscriptionSource.PAYPAL && s.status() != SubscriptionStatus.PENDING) return Optional.of(PAYPAL_ACTIVE);
            if (s.source() == SubscriptionSource.PAGOPLUX && !s.planId().equals(plan.id())) return Optional.of(PAGOPLUX_OTHER_PLAN);
        }
        return Optional.empty();
    }

    /** Motivo del 409 de {@link #checkPayPalAllowed}: la interfaz lo distingue del resto de {@code BILLING_STATE}. */
    static final String PAGOPLUX_PREPAID = "PAGOPLUX_PREPAID";
    /** Motivo de {@link #hasScheduledChange} en las opciones del checkout (el 409 del checkout de PayPal no lo lleva). */
    static final String SCHEDULED_CHANGE = "SCHEDULED_CHANGE";

    /**
     * Un cambio programado vivo (ya aprobado en PayPal): el checkout de PayPal lo rechaza, se cancela primero con /cancel, porque dos
     * suscripciones de PayPal con inicio igual cobrarían a la vez. Sin efectos.
     */
    static boolean hasScheduledChange(List<Sub> open, Instant now) {
        return open.stream().anyMatch(o -> o.status() == SubscriptionStatus.ACTIVE && o.effectiveFrom().isAfter(now));
    }

    /**
     * Function: prepaidPeriodAhead
     *
     * Fin del periodo del prepago de PagoPlux por el que {@link #checkPayPalAllowed} rechazaría un checkout de PayPal; vacío si no. Sin efectos.
      */
    static Optional<Instant> prepaidPeriodAhead(List<Sub> open, Instant now) {
        for (Sub s : open) {
            if (s.source() == SubscriptionSource.PAGOPLUX && s.status() == SubscriptionStatus.ACTIVE && s.currentPeriodEnd() != null
                    && s.currentPeriodEnd().isAfter(now)) {
                return Optional.of(s.currentPeriodEnd());
            }
        }
        return Optional.empty();
    }

    /**
     * La regla simétrica para un checkout de PayPal: con una {@code PAGOPLUX} vigente y con periodo por delante ⇒ 409 BILLING_STATE (motivo
     * {@value #PAGOPLUX_PREPAID} y el fin del periodo), porque su primera activación retiraría la fila prepago y la institución perdería lo
     * ya pagado (el crédito de mejora solo existe para PayPal; el de PagoPlux queda para el Plan 2). Con el periodo vencido no bloquea. Sin
     * efectos.
     */
    static void checkPayPalAllowed(List<Sub> open, Instant now) {
        Optional<Instant> end = prepaidPeriodAhead(open, now);
        if (end.isPresent()) throw new DomainException(ErrorCode.BILLING_STATE).withProperty("reason", PAGOPLUX_PREPAID).withProperty("periodEnd", end.get().toString());
    }

    /** {@link #checkPrepaidAllowed} con lo abierto ahora (lectura sin bloqueo, para la cotización). */
    void checkPrepaidAllowed(UUID tenantId, Plan plan) { checkPrepaidAllowed(subs.openOf(tenantId), plan); }

    /**
     * Por qué no se podría pagar ahora {@code plan} con cada medio (nulo = se puede), con las mismas reglas que rechazan al pagar: el
     * prepago de PagoPlux ({@link #prepaidBlock}) y el checkout de PayPal (primero {@link #hasScheduledChange}, después
     * {@link #checkPayPalAllowed}, con el fin del periodo prepago en {@code payPalPeriodEnd}). Lectura sin bloqueo, sin efectos.
     */
    public record PlanBlocks(String pagoPlux, String payPal, Instant payPalPeriodEnd) { }

    PlanBlocks planBlocks(UUID tenantId, Plan plan) {
        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        String pagoPlux = prepaidBlock(open, plan).orElse(null);
        if (hasScheduledChange(open, now)) return new PlanBlocks(pagoPlux, SCHEDULED_CHANGE, null);
        Instant end = prepaidPeriodAhead(open, now).orElse(null);
        return new PlanBlocks(pagoPlux, end != null ? PAGOPLUX_PREPAID : null, end);
    }

    private record Prepaid(UUID paymentId, Sub created) { }

    /**
     * Function: activatePrepaid
     *
     * Asienta un pago único de plan de PagoPlux y su efecto en una sola transacción bajo el bloqueo de la institución, sin llamadas a
     * PayPal. Primero el pago ({@code PLATFORM_PLAN}, {@code provider = 'PAGOPLUX'}, {@code external_ref = transactionId},
     * {@code paypal_sale_id} nulo): el índice único parcial decide. Si ya existía (reintento, también solapado con una llamada aún en
     * curso), devuelve su id sin repetir nada. Si se insertó ahora: con una PAGOPLUX vigente del mismo plan la extiende en la misma fila
     * ({@code [max(fin, ahora), +periodo)}, reiniciando el aviso de vencimiento); si no, retira lo abierto (cupón, manual o checkout de
     * PayPal sin aprobar: CANCELLED y marcadas, como {@link #grantManual}) y crea una {@code PAGOPLUX} ACTIVE desde ahora. Con una de
     * PayPal vigente o una PAGOPLUX de otro plan ({@link #checkPrepaidAllowed}) lanza 409 y no queda nada escrito. «Plan activado» solo
     * al crear, tras el commit. Devuelve el id del {@code billing_payment}.
     *
     * Parameters:
     *
     *    tenantId      - Institución que pagó.
     *    actor         - Usuario que pagó, si se conoce.
     *    planCode      - Plan pagado; no puede ser el gratuito.
     *    period        - Mensual o anual.
     *    transactionId - {@code id_transaccion} de PagoPlux, que es la referencia externa idempotente.
     *    amountCents   - Importe cobrado, positivo.
     *    paidAt        - Hora del pago; si es nula, ahora.
     *
     * Returns:
     *
     *    El id del {@code billing_payment}, nuevo o el ya registrado.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} si falta transacción, importe, periodo o plan; 409 {@code BILLING_STATE} si hay una de
     *    PayPal vigente o un prepago de otro plan.
     */
    public UUID activatePrepaid(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period, String transactionId, int amountCents, Instant paidAt) {
        if (transactionId == null || transactionId.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "transactionId");
        if (amountCents <= 0) throw new DomainException(ErrorCode.VALIDATION, "amountCents");
        if (period == null) throw new DomainException(ErrorCode.VALIDATION, "period");
        // El dinero ya se cobró: un plan desactivado después de cotizar se asienta igual; solo se rechaza lo que nunca pudo cotizarse.
        Plan plan = plans.byCode(planCode).filter(p -> p.kind() != PlanKind.FREE).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        Instant paid = paidAt != null ? paidAt : Instant.now();
        Prepaid done = tx.execute(st -> {
            subs.lockTenant(tenantId);
            UUID paymentId = UUID.randomUUID();
            PaymentStore.Payment payment = new PaymentStore.Payment(paymentId, tenantId, null, "PLATFORM_PLAN", amountCents, null, "COMPLETED", paid, null);
            if (!payments.insertExternalIfAbsent(payment, PaymentStore.PROVIDER_PAGOPLUX, transactionId)) {
                return new Prepaid(payments.idByExternal(PaymentStore.PROVIDER_PAGOPLUX, transactionId).orElseThrow(), null);
            }
            List<Sub> open = new ArrayList<>();
            for (Sub o : subs.openOf(tenantId).stream().sorted(Comparator.comparing(Sub::id)).toList()) {
                Sub fresh = locked(o);
                if (fresh.status().open()) open.add(fresh);
            }
            checkPrepaidAllowed(open, plan);   // lanza: se deshace también el pago
            Instant now = Instant.now();
            Optional<Sub> same = open.stream().filter(s -> s.source() == SubscriptionSource.PAGOPLUX && s.planId().equals(plan.id())).findFirst();
            Sub target;
            Sub created = null;
            if (same.isPresent()) {
                Sub cur = same.get();
                boolean running = cur.currentPeriodEnd() != null && cur.currentPeriodEnd().isAfter(now);
                Instant from = running ? cur.currentPeriodEnd() : now;
                target = cur.with(SubscriptionStatus.ACTIVE, running ? cur.currentPeriodStart() : now, plus(from, period), false).withExpiringNotified(null);
                subs.update(target);
                if (cancelRequested(cur)) subs.clearCancel(cur.id());   // pagar otra vez deja sin efecto la baja pedida de la prepago
            } else {
                String note = ("PagoPlux " + transactionId);
                created = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.PAGOPLUX, SubscriptionStatus.ACTIVE, null, now, now,
                        plus(now, period), false, null, null, null, note.length() > 500 ? note.substring(0, 500) : note, actor, now, now);
                target = created;
            }
            for (Sub o : open) {
                if (!o.id().equals(target.id())) subs.update(o.with(SubscriptionStatus.CANCELLED, o.currentPeriodStart(), o.currentPeriodEnd(), true));
            }
            if (created != null) subs.insert(created);
            payments.linkSubscription(paymentId, target.id());
            changed(tenantId);
            return new Prepaid(paymentId, created);
        });
        if (done.created() != null) emit(new Outcome(done.created(), () -> notifier.activated(done.created())));
        return done.paymentId();
    }

    /**
     * Function: revokeManual
     *
     * Revoca las suscripciones MANUAL abiertas de la institución: las vence bajo el bloqueo y avisa tras el commit.
     *
     * Parameters:
     *
     *    tenantId - Institución a la que se le retira el plan manual.
     *
     * Throws:
     *
     *    DomainException - 409 {@code BILLING_STATE} si no tiene ninguna manual abierta.
     */
    public void revokeManual(UUID tenantId) {
        List<Sub> manual = subs.openOf(tenantId).stream().filter(s -> s.source() == SubscriptionSource.MANUAL).toList();
        if (manual.isEmpty()) throw new DomainException(ErrorCode.BILLING_STATE);
        List<Outcome> done = tx.execute(st -> {
            subs.lockTenant(tenantId);
            List<Outcome> out = new ArrayList<>();
            for (Sub m : manual) {
                Sub fresh = locked(m);
                if (fresh.status().open()) out.add(expireNow(fresh));
            }
            return out;
        });
        done.forEach(this::emit);
    }

    /**
     * Function: writeUnderTenantLock
     *
     * Escritura sin PayPal que concede una suscripción nueva (canje de cupón): una sola transacción bajo el bloqueo de la institución
     * (primero ese, luego los de cada suscripción que {@code write} bloquee) y aviso de activación tras el commit. {@code write} corre ya
     * bajo el bloqueo y devuelve la suscripción concedida; si lanza, no se escribe nada ni se invalida nada.
     */
    Sub writeUnderTenantLock(UUID tenantId, java.util.function.Supplier<Sub> write) {
        Sub granted = tx.execute(st -> {
            subs.lockTenant(tenantId);
            Sub s = write.get();
            changed(tenantId);
            return s;
        });
        return emit(new Outcome(granted, () -> notifier.activated(granted)));
    }

    // ------------------------------------------------------------------ repaso (spec §6.5)

    /**
     * Function: isDue
     *
     * ¿Le toca vencer ya? ACTIVE/PAST_DUE con fin conocido; PAYPAL solo si está marcada para terminar (ACTIVE) o pasó la gracia (PAST_DUE).
      */
    static boolean isDue(Sub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null || (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE)) return false;
        if (s.source() != SubscriptionSource.PAYPAL) return s.currentPeriodEnd().isBefore(now);
        return s.status() == SubscriptionStatus.PAST_DUE ? s.currentPeriodEnd().plus(grace).isBefore(now)
                : s.cancelAtPeriodEnd() && s.currentPeriodEnd().isBefore(now);
    }

    /**
     * Function: expireIfDue
     *
     * Vence la suscripción si ya le toca. COUPON/MANUAL: vencimiento local. PAYPAL, sin tocar el estado local hasta confirmar en PayPal:
     *
     * - Marcada {@code cancel_at_period_end} (quiere terminar): se da de baja en PayPal y solo con la baja confirmada (o ya cancelada o
     *   desconocida allí) pasa a EXPIRED; si no se confirma, sigue abierta y marcada y el repaso la reintenta.
     * - Sin marcar (estado local posiblemente viejo, p. ej. un webhook de recuperación perdido): se lee PayPal primero; ACTIVE ⇒ se
     *   aplica (renovada) y no se cancela ni vence; SUSPENDED/CANCELLED/EXPIRED ⇒ misma baja confirmada que arriba.
     *
     * Las llamadas a PayPal quedan fuera de la transacción; el cambio local se relee y revalida bajo el bloqueo.
     */
    public Sub expireIfDue(Sub s, Duration grace) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (!isDue(cur, Instant.now(), grace)) return cur;
        if (cur.source() == SubscriptionSource.PAYPAL) {
            if (!cur.cancelAtPeriodEnd()) {
                PayPalClient.Subscription remote = null;
                try {
                    remote = paypal.getSubscription(config.current(), cur.paypalSubscriptionId());
                } catch (DomainException e) {
                    if (!notFound(e)) throw e;   // PayPal ya no la conoce: no cobra, se pasa a la baja confirmada
                }
                if (remote != null) {
                    String st = remote.status() == null ? "" : remote.status();
                    if ("ACTIVE".equals(st)) return apply(cur, remote);   // renovada: el estado local estaba viejo
                    if (!st.equals("SUSPENDED") && !st.equals("CANCELLED") && !st.equals("EXPIRED")) return cur;
                }
            }
            if (!tryCancel(cur, "Suscripción vencida")) return keepOpenFlagged(cur);
        }
        return emit(tx.execute(st -> {
            Sub fresh = locked(cur);
            if (!isDue(fresh, Instant.now(), grace)) return new Outcome(fresh, null);
            subs.confirmCancel(fresh.id(), Instant.now());   // PayPal ya no la cobra: si tenía la baja pendiente, queda confirmada
            return expireNow(reread(fresh));
        }));
    }

    /**
     * Function: keepOpenFlagged
     *
     * La baja en PayPal no se confirmó: la fila sigue abierta y marcada (y con {@code updated_at} nuevo) para que el repaso la reintente.
      */
    private Sub keepOpenFlagged(Sub cur) {
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            if (!fresh.status().open()) return fresh;
            Sub u = fresh.with(fresh.status(), fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            if (!fresh.cancelAtPeriodEnd()) changed(u.tenantId());
            return u;
        });
    }

    /**
     * Function: markExpiring
     *
     * Aviso único de «vence pronto» de una COUPON/MANUAL: marca y avisa bajo el bloqueo, de modo que dos nodos no lo dupliquen. Si ya hay
     * un cambio aprobado que empieza después («Contrate un plan…» sería falso), se marca igualmente pero sin aviso.
     */
    public Sub markExpiring(Sub s) {
        return emit(tx.execute(st -> {
            Sub fresh = locked(s);
            if (!fresh.status().open() || fresh.expiringNotifiedAt() != null) return new Outcome(fresh, null);
            Sub u = fresh.withExpiringNotified(Instant.now());
            subs.update(u);
            boolean succeeded = subs.scheduledOf(u.tenantId(), Instant.now()).filter(n -> !n.id().equals(u.id())).isPresent();
            return new Outcome(u, succeeded ? null : () -> notifier.expiring(u));
        }));
    }

    /**
     * Function: abandonPending
     *
     * PENDING sin aprobar pasadas 24 h. Antes se lee PayPal: si la persona aprobó tarde (ACTIVE) o PayPal ya la cerró, se concilia como
     * siempre. Si sigue APPROVAL_PENDING (o PayPal ya no la conoce) se cierra solo aquí, sin pedir la baja: una suscripción sin aprobar no
     * puede cobrar y PayPal solo admite cancelar ACTIVE/SUSPENDED (R22). Si la aprueba después, el retorno o el webhook la ven «varada» y
     * {@link #retireStranded} la da de baja en PayPal. Si no se puede leer, se deja como está (no se cierra a ciegas).
     */
    public Sub abandonPending(Sub s) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (cur.status() != SubscriptionStatus.PENDING) return cur;
        if (cur.source() == SubscriptionSource.PAYPAL) {
            PayPalClient.Subscription remote = null;
            try {
                remote = paypal.getSubscription(config.current(), cur.paypalSubscriptionId());
            } catch (DomainException e) {
                if (!notFound(e)) throw e;
            }
            if (remote != null && !"APPROVAL_PENDING".equals(remote.status())) return apply(cur, remote);
        }
        return closePending(cur);
    }

    /**
     * Function: closePending
     *
     * Cierra (CANCELLED, marcada) una PENDING que no cobra, relevéndola bajo su bloqueo: si entretanto se activó, no se toca.
      */
    private Sub closePending(Sub cur) {
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            if (fresh.status() != SubscriptionStatus.PENDING) return fresh;
            Sub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            changed(u.tenantId());
            return u;
        });
    }

    // ------------------------------------------------------------------ utilidades

    /** Bajo el bloqueo asesor de la suscripción (exige transacción), relee la fila; {@code fallback} si ya no existe. */
    private Sub locked(Sub s) {
        subs.lock(s.id());
        return subs.byId(s.id()).orElse(s);
    }

    /** Relee la fila tras {@code requestCancel}/{@code confirmCancel} (que no pasan por el record); dentro de la transacción y bajo el bloqueo. */
    private Sub reread(Sub s) { return subs.byId(s.id()).orElse(s); }

    /** ¿La cobra PayPal? (de PayPal y con su suscripción creada allí). */
    private static boolean chargedByPayPal(Sub s) { return s.source() == SubscriptionSource.PAYPAL && s.paypalSubscriptionId() != null; }

    /** ¿Le queda periodo pagado por delante? */
    private static boolean periodAhead(Sub s, Instant now) { return s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(now); }

    private Optional<Sub> lockedById(UUID id) {
        subs.lock(id);
        return subs.byId(id);
    }

    /**
     * Baja la suscripción en PayPal y propaga el fallo. No-op si no es de PayPal. PayPal solo admite cancelar ACTIVE/SUSPENDED (422
     * SUBSCRIPTION_STATUS_INVALID para el resto), así que no es un error que ya no cobre: CANCELLED, EXPIRED, desconocida o aún
     * APPROVAL_PENDING (sin aprobar no cobra; si se aprueba después, la concilia {@link #retireStranded}, R22). Una PENDING local se lee
     * antes y, si sigue sin aprobar, ni se intenta la baja.
     */
    private void cancelStrict(Sub s, String reason) {
        if (s.source() != SubscriptionSource.PAYPAL) return;
        PayPalConfig c = config.current();
        if (s.status() == SubscriptionStatus.PENDING) {
            String remote;
            try {
                remote = paypal.getSubscription(c, s.paypalSubscriptionId()).status();
            } catch (DomainException e) {
                if (notFound(e)) return;
                throw e;
            }
            if (notCharging(remote)) return;
        }
        try {
            paypal.cancelSubscription(c, s.paypalSubscriptionId(), reason);
        } catch (DomainException e) {
            String remote;
            try {
                remote = paypal.getSubscription(c, s.paypalSubscriptionId()).status();
            } catch (DomainException again) {
                if (notFound(again)) return;   // PayPal ya no la conoce: no puede cobrar
                throw e;
            }
            if (!notCharging(remote)) throw e;
        }
    }

    /** Estados de PayPal en los que la suscripción no cobra ni puede cobrar sin una nueva aprobación. APPROVED (transitorio) sí cuenta como viva. */
    private static boolean notCharging(String remoteStatus) {
        return cloud.aulasvirtuales.lms.billing.PayPalStatus.of(remoteStatus).notCharging();
    }

    private static boolean notFound(DomainException e) { return Integer.valueOf(404).equals(e.properties().get("status")); }

    /** {@code true} si PayPal ya no cobra la suscripción (cancelada ahora, ya cancelada o no es de PayPal); {@code false}, registrado, si falló. */
    private boolean tryCancel(Sub s, String reason) {
        try {
            cancelStrict(s, reason);
            return true;
        } catch (DomainException e) {
            log.warn("No se pudo cancelar en PayPal la suscripción {}", s.id());
            return false;
        }
    }

    /** Una pendiente de aprobación no cobra: allí la baja es de mejor esfuerzo; las demás propagan el fallo. */
    private boolean cancelRemote(Sub s, String reason) {
        if (s.status() == SubscriptionStatus.PENDING) return tryCancel(s, reason);
        cancelStrict(s, reason);
        return true;
    }

    private Sub emit(Outcome o) {
        if (o.notice() != null) {
            try {
                o.notice().run();
            } catch (RuntimeException e) {
                log.warn("No se pudo emitir el aviso de la suscripción {} ({})", o.sub().id(), e.getClass().getSimpleName());
            }
        }
        return o.sub();
    }

    /**
     * Function: changed
     *
     * Invalida la caché ya y, si hay transacción, también tras el commit (otras réplicas la refrescan por TTL).
      */
    void changed(UUID tenantId) {
        entitlements.invalidate(tenantId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { events.publishEvent(new SubscriptionChanged(tenantId)); }
            });
        } else events.publishEvent(new SubscriptionChanged(tenantId));
    }
}
