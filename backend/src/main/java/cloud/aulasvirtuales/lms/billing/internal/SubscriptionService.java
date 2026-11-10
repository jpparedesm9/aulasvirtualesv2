package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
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

    public record Checkout(UUID subscriptionId, String approveUrl) { }
    /**
     * Lo que supondrá contratar el plan: si es una subida, el crédito que se descuenta en días (0 si se cobra ahora) y cuándo será el
     * primer cobro en PayPal (ahora si es subida sin crédito; fin del periodo vigente si no es subida).
     */
    public record ChangePreview(boolean upgrade, long creditCents, Instant firstChargeAt) { }
    /** Inicio del cobro en PayPal (nulo = al aprobar) calculado para un cambio de plan; lo comparten checkout y previsualización. */
    private record Start(boolean upgrade, long creditCents, Instant startTime) { }
    /** {@code pending}: el checkout de PayPal abierto más reciente (aún sin aprobar), sea cual sea su effective_from (spec §6.2, E11). */
    public record Overview(Entitlement entitlement, Sub current, Sub scheduled, Sub pending, List<PaymentStore.Payment> payments, boolean paypalConfigured) { }

    /** Resultado de una escritura: la fila resultante y el aviso (si procede) que se emite después del commit. */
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

    public Overview overview(UUID tenantId) {
        Instant now = Instant.now();
        return new Overview(entitlements.current(tenantId), subs.currentOf(tenantId, now).orElse(null), subs.scheduledOf(tenantId, now).orElse(null),
                pendingOf(tenantId).orElse(null), payments.ofTenant(tenantId, 50), config.current().configured());
    }

    /** El checkout abierto (PENDING de PayPal, no marcado para retirarse) más reciente de la institución. */
    private Optional<Sub> pendingOf(UUID tenantId) {
        return subs.openOf(tenantId).stream()
                .filter(s -> s.status() == SubscriptionStatus.PENDING && s.source() == SubscriptionSource.PAYPAL && !s.cancelAtPeriodEnd())
                .max(Comparator.comparing(Sub::createdAt));
    }

    // ------------------------------------------------------------------ checkout y retorno (spec §6.1, §6.2)

    /** Plan contratable por PayPal en el periodo pedido; si no, 422. */
    private Plan purchasable(String planCode, SubscriptionPeriod period) {
        Plan plan = catalog.activeByCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE || plan.monthlyPriceCents() == 0) throw new DomainException(ErrorCode.VALIDATION, "planCode: use cancelar para pasar al plan gratuito");
        if (period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        return plan;
    }

    /** Previsualiza el cambio con el mismo cálculo que fijará el {@code start_time} del checkout. */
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

    public Checkout checkout(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period) {
        Plan plan = purchasable(planCode, period);
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);

        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        // Un cambio programado vivo (ya aprobado en PayPal) se cancela primero con /cancel: dos suscripciones de PayPal con inicio igual cobrarían a la vez.
        if (open.stream().anyMatch(o -> o.status() == SubscriptionStatus.ACTIVE && o.effectiveFrom().isAfter(now))) throw new DomainException(ErrorCode.BILLING_STATE);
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

    public Sub afterReturn(UUID tenantId, UUID subscriptionId) {
        Sub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return reconcile(s);
    }

    // ------------------------------------------------------------------ conciliación (spec §6.3)

    /** Lee PayPal y aplica el estado. Idempotente: llamarla dos veces no cambia nada la segunda. */
    public Sub reconcile(Sub s) {
        // Una fila terminal también se lee: si PayPal la tiene ACTIVE o SUSPENDED cobra sin derecho y hay que darla de baja allí.
        if (s.source() != SubscriptionSource.PAYPAL) return s;
        PayPalClient.Subscription remote = paypal.getSubscription(config.current(), s.paypalSubscriptionId());
        return apply(s, remote);
    }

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

    /** Vigente en PayPal pero no aquí: se da de baja allí (mejor esfuerzo, registrado). Una PENDING marcada se cierra solo si PayPal confirma. */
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
            Sub fresh = locked(s);
            if (!fresh.status().open()) return new Outcome(fresh, null);
            Instant now = Instant.now();
            if (!first && cancelledNow && fresh.effectiveFrom().isAfter(now)) {   // programada que nunca rigió y PayPal ya no cobra
                Sub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
                subs.update(u);
                changed(u.tenantId());
                return new Outcome(u, null);
            }
            Instant start = remote.startTime() != null ? remote.startTime() : (fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now);
            // Inicio futuro (subida con crédito o cambio programado): aún no se ha cobrado nada, así que el periodo termina en el primer
            // cobro, diga lo que diga PayPal. Si el periodo se alargara (p. ej. a inicio + periodo, cuando falta next_billing_time), cancelar
            // justo después conservaría el plan un periodo sin pagar y una segunda subida acreditaría esos días.
            Instant end = start.isAfter(now) ? start
                    : remote.nextBillingTime() != null ? remote.nextBillingTime() : plus(start, fresh.period());
            boolean isFirst = fresh.status() == SubscriptionStatus.PENDING;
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
     * Una sustituida o sobrante se marca CANCELLED solo si PayPal confirmó su baja; si no, sigue abierta con cancel_at_period_end.
     */
    private Sub activateFirstTime(Sub s, Instant now, Map<UUID, Boolean> cancelled) {
        Optional<Sub> replaced = Optional.ofNullable(s.replacesId()).flatMap(this::lockedById).filter(r -> r.status().open());
        for (Sub other : subs.openOf(s.tenantId()).stream().sorted(Comparator.comparing(Sub::id)).toList()) {
            if (other.id().equals(s.id()) || replaced.map(r -> r.id().equals(other.id())).orElse(false)) continue;
            lockedById(other.id()).filter(f -> f.status().open()).ifPresent(f -> {
                boolean ok = f.source() != SubscriptionSource.PAYPAL || Boolean.TRUE.equals(cancelled.get(f.id()));
                subs.update(f.with(ok ? SubscriptionStatus.CANCELLED : f.status(), f.currentPeriodStart(), f.currentPeriodEnd(), true));
            });
        }
        if (replaced.isEmpty()) return s.withEffectiveFrom(now);
        Sub old = replaced.get();
        boolean upgrade = isUpgrade(plans.byId(old.planId()).orElseThrow(), plans.byId(s.planId()).orElseThrow());
        Instant from = upgrade || old.currentPeriodEnd() == null || !old.currentPeriodEnd().isAfter(now) ? now : old.currentPeriodEnd();
        boolean confirmed = old.source() != SubscriptionSource.PAYPAL || Boolean.TRUE.equals(cancelled.get(old.id()));
        boolean immediately = (from.equals(now) || old.status() == SubscriptionStatus.PENDING) && confirmed;
        subs.update(old.with(immediately ? SubscriptionStatus.CANCELLED : old.status(), old.currentPeriodStart(), old.currentPeriodEnd(), true));
        return s.withEffectiveFrom(from);
    }

    static boolean isUpgrade(Plan from, Plan to) {
        if (to.kind() == PlanKind.COMMUNITY) return from.kind() != PlanKind.COMMUNITY;
        if (from.kind() == PlanKind.COMMUNITY) return false;
        return to.maxUsers() == null || (from.maxUsers() != null && to.maxUsers() > from.maxUsers());
    }

    static Instant plus(Instant start, SubscriptionPeriod period) {
        return start.atOffset(ZoneOffset.UTC).plus(period == SubscriptionPeriod.ANNUAL ? java.time.Period.ofYears(1) : java.time.Period.ofMonths(1)).toInstant();
    }

    /** PayPal canceló o venció la suscripción: con periodo pagado por delante conserva el derecho hasta su fin; si no, vence. Dentro de una transacción. */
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
        if (fresh.currentPeriodEnd() != null && fresh.currentPeriodEnd().isAfter(now)) {
            if (fresh.cancelAtPeriodEnd()) return new Outcome(fresh, null);
            Sub u = fresh.with(fresh.status(), fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            changed(u.tenantId());
            return new Outcome(u, null);
        }
        return expireNow(fresh);
    }

    /**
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

    public Sub markPastDue(Sub s) { return emit(tx.execute(st -> pastDue(s))); }

    private Outcome pastDue(Sub s) {
        Sub fresh = locked(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return new Outcome(fresh, null);
        Sub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        return new Outcome(u, () -> notifier.paymentFailed(u));
    }

    public Sub expire(Sub s) {
        return emit(tx.execute(st -> {
            Sub fresh = locked(s);
            return fresh.status().open() ? expireNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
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

    // ------------------------------------------------------------------ cancelar (spec §6.4) y manual (spec §6.6)

    public void cancel(UUID tenantId) {
        Instant now = Instant.now();
        Optional<Sub> ending = subs.currentOf(tenantId, now).filter(s -> !s.cancelAtPeriodEnd());
        // Lo que aún no rige se cierra: el cambio programado (ACTIVE futura) y todo checkout PENDING, tenga o no effective_from futuro.
        List<Sub> notYet = subs.openOf(tenantId).stream()
                .filter(s -> s.status() == SubscriptionStatus.PENDING || (s.status() == SubscriptionStatus.ACTIVE && s.effectiveFrom().isAfter(now)))
                .sorted(Comparator.comparing(Sub::id)).toList();
        if (notYet.isEmpty() && ending.isEmpty()) throw new DomainException(ErrorCode.BILLING_STATE);
        // Qué pendientes quedaron confirmadas como «no cobran» en PayPal; las que no, se dejan abiertas y marcadas para que el repaso las dé
        // de baja (una aprobada que PayPal no dejó cancelar seguiría cobrando si se cerrara a ciegas).
        Set<UUID> settled = new HashSet<>();
        for (Sub s : notYet) if (cancelRemote(s, "Cancelación del administrador")) settled.add(s.id());
        ending.ifPresent(s -> cancelRemote(s, "Cancelación del administrador"));
        // bajo el bloqueo de la institución: primero las que aún no rigen (por id) y después la vigente
        Optional<Sub> flagged = tx.execute(st -> {
            subs.lockTenant(tenantId);
            for (Sub s : notYet) {
                Sub fresh = locked(s);
                if (!fresh.status().open()) continue;
                // Una que era PENDING y entretanto se activó (la aprobaron y el webhook llegó) ya puede cobrar: no se cierra sin baja en PayPal.
                boolean closable = settled.contains(s.id()) && (s.status() != SubscriptionStatus.PENDING || fresh.status() == SubscriptionStatus.PENDING);
                SubscriptionStatus next = closable ? SubscriptionStatus.CANCELLED : fresh.status();
                if (closable || !fresh.cancelAtPeriodEnd()) {
                    subs.update(fresh.with(next, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true));
                }
            }
            Optional<Sub> done = ending.map(this::locked).filter(f -> f.status().open() && !f.cancelAtPeriodEnd())
                    .map(f -> f.with(f.status(), f.currentPeriodStart(), f.currentPeriodEnd(), true));
            done.ifPresent(subs::update);
            changed(tenantId);
            return done;
        });
        flagged.ifPresent(s -> emit(new Outcome(s, () -> notifier.cancelled(s))));
    }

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

    /** ¿Le toca vencer ya? ACTIVE/PAST_DUE con fin conocido; PAYPAL solo si está marcada para terminar (ACTIVE) o pasó la gracia (PAST_DUE). */
    static boolean isDue(Sub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null || (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE)) return false;
        if (s.source() != SubscriptionSource.PAYPAL) return s.currentPeriodEnd().isBefore(now);
        return s.status() == SubscriptionStatus.PAST_DUE ? s.currentPeriodEnd().plus(grace).isBefore(now)
                : s.cancelAtPeriodEnd() && s.currentPeriodEnd().isBefore(now);
    }

    /**
     * Vence la suscripción si ya le toca. COUPON/MANUAL: vencimiento local. PAYPAL, sin tocar el estado local hasta confirmar en PayPal:
     * <ul>
     *   <li>marcada {@code cancel_at_period_end} (quiere terminar): se da de baja en PayPal y solo con la baja confirmada (o ya cancelada o
     *       desconocida allí) pasa a EXPIRED; si no se confirma, sigue abierta y marcada y el repaso la reintenta;</li>
     *   <li>sin marcar (estado local posiblemente viejo, p. ej. un webhook de recuperación perdido): se lee PayPal primero; ACTIVE ⇒ se
     *       aplica (renovada) y no se cancela ni vence; SUSPENDED/CANCELLED/EXPIRED ⇒ misma baja confirmada que arriba.</li>
     * </ul>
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
            return isDue(fresh, Instant.now(), grace) ? expireNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /** La baja en PayPal no se confirmó: la fila sigue abierta y marcada (y con {@code updated_at} nuevo) para que el repaso la reintente. */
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

    /** Cierra (CANCELLED, marcada) una PENDING que no cobra, relevéndola bajo su bloqueo: si entretanto se activó, no se toca. */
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

    /** Invalida la caché ya y, si hay transacción, también tras el commit (otras réplicas la refrescan por TTL). */
    void changed(UUID tenantId) {
        entitlements.invalidate(tenantId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { events.publishEvent(new SubscriptionChanged(tenantId)); }
            });
        } else events.publishEvent(new SubscriptionChanged(tenantId));
    }
}
