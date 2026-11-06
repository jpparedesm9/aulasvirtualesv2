package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.CouponStore.Coupon;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponBatchResult;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponBatchSend;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponUpdate;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Cupones del superadmin (spec §9): regalan un periodo de un plan. El canje no habla con PayPal; escribe en una sola transacción bajo el
 * bloqueo asesor de la institución (el mismo del ciclo de vida, antes que los de cada suscripción) y evalúa ahí «¿hay una pagada?».
 * Un único error ({@code COUPON_INVALID}) para todo lo que no sea «hay pagada vigente» ({@code COUPON_NOT_APPLICABLE}), de modo que no
 * revela qué códigos existen.
 */
@Service
public class CouponService {

    private static final Pattern CODE = Pattern.compile("^[A-Z0-9]{8,24}$");
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";   // sin 0/O/1/I
    static final int MAX_ATTEMPTS = 5;
    static final Duration WINDOW = Duration.ofMinutes(10);

    /** Intentos de una institución desde que abrió su ventana de 10 minutos. */
    private record Window(Instant startedAt, AtomicInteger count) { }

    private final SecureRandom random = new SecureRandom();
    /**
     * Límite de intentos en memoria de cada réplica (igual que la clave de autoservicio de matrícula): con N réplicas el tope efectivo es
     * N×5 por ventana. Basta como freno a la fuerza bruta de códigos de 12 caracteres; el canje en sí es atómico en base de datos.
     */
    private final Cache<UUID, Window> attempts = Caffeine.newBuilder().expireAfterWrite(WINDOW).maximumSize(100_000).build();

    private static final Logger log = LoggerFactory.getLogger(CouponService.class);
    /** Suficiente para rechazar lo que no parece un correo; el proveedor de correo hace la validación real al entregar. */
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private final CouponStore coupons;
    private final BillingPlanStore plans;
    private final SubscriptionStore subs;
    private final SubscriptionService subscriptions;
    private final CouponInvitationMailer mailer;

    CouponService(CouponStore coupons, BillingPlanStore plans, SubscriptionStore subs, SubscriptionService subscriptions, CouponInvitationMailer mailer) {
        this.coupons = coupons;
        this.plans = plans;
        this.subs = subs;
        this.subscriptions = subscriptions;
        this.mailer = mailer;
    }

    public String generateCode() {
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    public Coupon create(UUID actor, CouponCreate in) {
        Plan plan = grantablePlan(in.planCode(), in.period(), in.grantDays());
        String code = in.code() == null || in.code().isBlank() ? generateCode() : in.code().trim().toUpperCase(Locale.ROOT);
        if (!CODE.matcher(code).matches()) throw new DomainException(ErrorCode.VALIDATION, "code");
        if (coupons.byCode(code).isPresent()) throw new DomainException(ErrorCode.CONFLICT);
        Coupon c = new Coupon(UUID.randomUUID(), code, plan.id(), in.period(), in.maxRedemptions(), 0, in.expiresAt(), true, in.note(), actor, Instant.now(),
                in.grantDays(), null, null, null);
        coupons.insert(c);
        return coupons.byId(c.id()).orElse(c);
    }

    /** Plan de pago existente; el periodo anual exige que el plan lo admita, salvo que la duración vaya en días (el periodo es entonces nominal). */
    private Plan grantablePlan(String planCode, SubscriptionPeriod period, Integer grantDays) {
        Plan plan = plans.byCode(planCode.trim().toUpperCase(Locale.ROOT)).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE) throw new DomainException(ErrorCode.VALIDATION, "planCode");
        if (grantDays == null && period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        return plan;
    }

    /**
     * Envío por lote (ADR-0102): un cupón de un solo uso por correo (limpiados, en minúsculas y sin repetidos), todos del mismo plan, duración
     * y caducidad, agrupados por {@code batchId}. Cada correo se envía al momento; si falla, el cupón queda creado sin {@code sentAt} y el
     * superadmin puede reenviarlo o copiar el código. Los correos con formato inválido se devuelven en {@code invalid} y no crean nada.
     */
    public CouponBatchResult sendBatch(UUID actor, CouponBatchSend in, Locale locale) {
        Plan plan = grantablePlan(in.planCode(), in.period(), in.grantDays());
        if (in.expiresAt() != null && !in.expiresAt().isAfter(Instant.now())) throw new DomainException(ErrorCode.VALIDATION, "expiresAt");
        Set<String> emails = new LinkedHashSet<>();
        List<String> invalid = new ArrayList<>();
        for (String raw : in.emails()) {
            String e = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
            if (e.isEmpty()) continue;
            if (EMAIL.matcher(e).matches() && e.length() <= 254) emails.add(e); else invalid.add(raw.strip());
        }
        if (emails.isEmpty()) throw new DomainException(ErrorCode.VALIDATION, "emails");
        UUID batch = UUID.randomUUID();
        List<CouponView> created = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String e : emails) {
            Coupon c = new Coupon(UUID.randomUUID(), uniqueCode(), plan.id(), in.period(), 1, 0, in.expiresAt(), true, in.note(), actor, Instant.now(),
                    in.grantDays(), e, null, batch);
            coupons.insert(c);
            Coupon fresh = coupons.byId(c.id()).orElse(c);
            if (deliver(fresh, plan, in.message(), locale)) fresh = coupons.byId(c.id()).orElse(fresh); else failed.add(e);
            created.add(view(fresh, plan.code()));
        }
        return new CouponBatchResult(batch, created.size(), created.size() - failed.size(), failed, invalid, created);
    }

    /** Reenvía el correo de un cupón con destinatario (por ejemplo, tras un fallo del proveedor); 409 si no es de invitación o ya se canjeó. */
    public Coupon resend(UUID id, String message, Locale locale) {
        Coupon c = coupons.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (c.recipientEmail() == null || c.redeemedCount() >= c.maxRedemptions() || !c.active()) throw new DomainException(ErrorCode.BILLING_STATE);
        Plan plan = plans.byId(c.planId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!deliver(c, plan, message, locale)) throw new DomainException(ErrorCode.MAIL_FAILED);
        return coupons.byId(id).orElse(c);
    }

    private boolean deliver(Coupon c, Plan plan, String message, Locale locale) {
        try {
            mailer.send(c, plan, message, locale);
            coupons.markSent(c.id(), Instant.now());
            return true;
        } catch (RuntimeException e) {
            log.warn("Invitación {} a {} no enviada: {}", c.code(), c.recipientEmail(), e.toString());
            return false;
        }
    }

    private String uniqueCode() {
        for (int i = 0; i < 10; i++) {
            String code = generateCode();
            if (coupons.byCode(code).isEmpty()) return code;
        }
        throw new IllegalStateException("No se pudo generar un código de cupón único");
    }

    public static CouponView view(Coupon c, String planCode) {
        return new CouponView(c.id(), c.code(), planCode, c.period(), c.maxRedemptions(), c.redeemedCount(), c.expiresAt(), c.active(), c.note(), c.createdAt(),
                c.grantDays(), c.recipientEmail(), c.sentAt(), c.batchId());
    }

    public Coupon update(UUID id, CouponUpdate in) {
        if (coupons.byId(id).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!coupons.update(id, in.active(), in.expiresAt(), Boolean.TRUE.equals(in.clearExpiry()), in.maxRedemptions(), in.note())) {
            throw new DomainException(ErrorCode.VALIDATION, "maxRedemptions");   // por debajo de lo ya canjeado
        }
        return coupons.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Canjea un cupón: consume un uso, retira el cupón abierto anterior de la institución e inserta la nueva suscripción COUPON y el canje,
     * todo en una transacción bajo el bloqueo de la institución. Si hay una suscripción abierta que no sea de cupón, 409 sin consumir nada.
     */
    public Sub redeem(UUID tenantId, UUID userId, String rawCode) {
        throttle(tenantId);
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        return subscriptions.writeUnderTenantLock(tenantId, () -> {
            Instant now = Instant.now();
            Coupon c = coupons.byCode(code).filter(x -> usable(x, now)).orElseThrow(() -> new DomainException(ErrorCode.COUPON_INVALID));
            if (coupons.redeemedBy(c.id(), tenantId)) throw new DomainException(ErrorCode.COUPON_INVALID);
            List<Sub> open = subs.openOf(tenantId);
            // Después de validar el cupón: un código inválido da siempre el mismo error, haya o no una suscripción pagada.
            if (open.stream().anyMatch(s -> s.source() != SubscriptionSource.COUPON)) throw new DomainException(ErrorCode.COUPON_NOT_APPLICABLE);
            if (!coupons.consume(c.id())) throw new DomainException(ErrorCode.COUPON_INVALID);   // la fila decide: agotado o desactivado en este instante
            for (Sub previous : open.stream().sorted(Comparator.comparing(Sub::id)).toList()) {   // el cupón anterior lo sustituye el nuevo
                subs.lock(previous.id());
                Sub fresh = subs.byId(previous.id()).orElse(previous);
                if (fresh.status().open()) subs.update(fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true));
            }
            Instant end = c.grantDays() != null ? now.plus(Duration.ofDays(c.grantDays())) : SubscriptionService.plus(now, c.period());
            Sub s = new Sub(UUID.randomUUID(), tenantId, c.planId(), c.period(), SubscriptionSource.COUPON, SubscriptionStatus.ACTIVE, null, now, now,
                    end, false, c.id(), null, null, null, userId, now, now);
            subs.insert(s);
            if (!coupons.insertRedemption(c.id(), tenantId, s.id(), userId)) throw new DomainException(ErrorCode.COUPON_INVALID);   // ya canjeado: deshace todo
            return s;
        });
    }

    private static boolean usable(Coupon c, Instant now) {
        return c.active() && c.redeemedCount() < c.maxRedemptions() && (c.expiresAt() == null || c.expiresAt().isAfter(now));
    }

    /** Cuenta todo intento (acierte o no) y corta al sexto dentro de la ventana, con el tiempo que falta para que se abra otra. */
    private void throttle(UUID tenantId) {
        Window w = attempts.get(tenantId, k -> new Window(Instant.now(), new AtomicInteger()));
        if (w.count().incrementAndGet() > MAX_ATTEMPTS) {
            long retry = Math.max(1, Duration.between(Instant.now(), w.startedAt().plus(WINDOW)).toSeconds());
            throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
        }
    }
}
