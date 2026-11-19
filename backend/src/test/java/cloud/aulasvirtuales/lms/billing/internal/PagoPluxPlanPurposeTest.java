package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.Quote;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.QuoteRequest;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.CreateIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Planes prepago con PagoPlux (spec 2026-11-18 §4.6 PLAN, §4.7): cotización desde el catálogo, conflictos con PayPal y con otro plan
 * PagoPlux, creación y extensión de la suscripción {@code PAGOPLUX}, sustitución de cupón o manual, idempotencia por
 * {@code (provider, external_ref)} también con dos llamadas solapadas, vencimiento por el repaso, resumen y tarifa estimada.
 */
class PagoPluxPlanPurposeTest extends BillingTestSupport {

    @Autowired PagoPluxPlanPurpose purpose;
    @Autowired PlanCatalogService catalog;
    @Autowired BillingReconciler reconciler;
    @Autowired BillingTerms terms;
    @Autowired SubscriptionService service;
    @Autowired IntentService intentService;

    @BeforeEach
    void enablePagoPlux() { PagoPluxTestSettings.configure(settings, rootId); }

    @AfterEach
    void disablePagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    // ------------------------------------------------------------------ utilidades

    private Quote quote(String ref) { return purpose.quote(new QuoteRequest(t.tenantId(), t.adminUserId(), "PLAN", ref)); }

    private PaidIntent paid(String ref, String transactionId) {
        String[] parts = ref.split(":");
        Plan plan = plans.byCode(parts[0]).orElseThrow();
        int amount = catalog.priceCents(plan, SubscriptionPeriod.valueOf(parts[1]));
        return new PaidIntent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", ref, amount, transactionId, "voucher-" + transactionId,
                Instant.now());
    }

    private UUID fulfill(String ref, String transactionId) { return purpose.fulfill(paid(ref, transactionId)); }

    private static String tx() { return "TX-" + UUID.randomUUID(); }

    private Sub current() { return subs.currentOf(t.tenantId(), Instant.now()).orElseThrow(); }

    private List<Sub> open() { return subs.openOf(t.tenantId()); }

    private long count(String sql) { return superuserCount(sql); }

    private long paymentsOf(String transactionId) {
        return count("SELECT count(*) FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = '" + transactionId + "'");
    }

    private long notices(String type) {
        return count("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'");
    }

    /** Suscripción PAYPAL vigente insertada a mano (sin llamar a PayPal): basta para la regla de conflictos. */
    private Sub livePayPal(String code) {
        Instant now = Instant.now();
        Sub s = new Sub(UUID.randomUUID(), t.tenantId(), plans.byCode(code).orElseThrow().id(), SubscriptionPeriod.MONTHLY, SubscriptionSource.PAYPAL,
                SubscriptionStatus.ACTIVE, "I-PPX-" + UUID.randomUUID(), now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(29)),
                false, null, null, null, null, null, now, now);
        subs.insert(s);
        entitlementService.invalidate(t.tenantId());
        return s;
    }

    private static void assertState(Throwable e) {
        assertThat(e).isInstanceOf(DomainException.class);
        assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.BILLING_STATE);
    }

    // ------------------------------------------------------------------ cotización

    @Test
    void quotePricesFromCatalog() {
        Plan basic = plans.byCode("BASIC").orElseThrow();
        assertThat(purpose.supports("PLAN")).isTrue();
        assertThat(purpose.supports("PACK")).isFalse();

        Quote monthly = quote("BASIC:MONTHLY");
        assertThat(monthly.amountCents()).isEqualTo(basic.monthlyPriceCents()).isEqualTo(catalog.priceCents(basic, SubscriptionPeriod.MONTHLY));
        assertThat(monthly.description()).isEqualTo("Aulas Virtuales · Plan " + basic.name() + " (mes)");

        Quote annual = quote("BASIC:ANNUAL");
        assertThat(annual.amountCents()).isEqualTo(catalog.priceCents(basic, SubscriptionPeriod.ANNUAL)).isGreaterThan(monthly.amountCents());
        assertThat(annual.description()).isEqualTo("Aulas Virtuales · Plan " + basic.name() + " (año)");

        // no contratables: FREE, inactivo, referencia mal formada y anual no permitido
        assertThatThrownBy(() -> quote("FREE:MONTHLY")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> quote("COMMUNITY:MONTHLY")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> quote("BASIC")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> quote("BASIC:WEEKLY")).isInstanceOf(DomainException.class);
        superuser("UPDATE billing_plan SET annual_allowed = false WHERE code = 'BASIC'");
        try {
            assertThatThrownBy(() -> quote("BASIC:ANNUAL")).isInstanceOf(DomainException.class);
            assertThat(quote("BASIC:MONTHLY").amountCents()).isEqualTo(basic.monthlyPriceCents());
        } finally {
            superuser("UPDATE billing_plan SET annual_allowed = true WHERE code = 'BASIC'");
        }
    }

    @Test
    void quoteRejectsLivePayPalSubscription() {
        livePayPal("BASIC");
        assertThatThrownBy(() -> quote("BASIC:MONTHLY")).satisfies(PagoPluxPlanPurposeTest::assertState);
        assertThatThrownBy(() -> quote("PRO:MONTHLY")).satisfies(PagoPluxPlanPurposeTest::assertState);
        // y si el pago llega igualmente (carrera con una aprobación en PayPal), no se asienta nada ni se concede nada
        String tx = tx();
        assertThatThrownBy(() -> fulfill("PRO:MONTHLY", tx)).satisfies(PagoPluxPlanPurposeTest::assertState);
        assertThat(paymentsOf(tx)).isZero();
        assertThat(open()).extracting(Sub::source).containsExactly(SubscriptionSource.PAYPAL);
    }

    @Test
    void quoteRejectsOtherPagoPluxPlan() {
        fulfill("BASIC:MONTHLY", tx());
        assertThatThrownBy(() -> quote("PRO:MONTHLY")).satisfies(PagoPluxPlanPurposeTest::assertState);
        assertThat(quote("BASIC:MONTHLY").amountCents()).isEqualTo(plans.byCode("BASIC").orElseThrow().monthlyPriceCents());   // mismo plan: extiende
        String tx = tx();
        assertThatThrownBy(() -> fulfill("PRO:MONTHLY", tx)).satisfies(PagoPluxPlanPurposeTest::assertState);
        assertThat(paymentsOf(tx)).isZero();
    }

    // ------------------------------------------------------------------ tope por referencia (C6)

    private CreateIntent planIntent(String ref) {
        return new CreateIntent(t.tenantId(), t.adminUserId(), "PLAN", ref, new Payer("1710034065", "Admin", "0991234567", "Calle 1", "admin@x.test"));
    }

    private long planIntents(String ref) {
        return count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "' AND purpose = 'PLAN' AND purpose_ref = '" + ref + "'");
    }

    @Test
    void spellingsOfOnePlanReferenceShareThePerReferenceCapAndAreStoredCanonical() {
        for (String s : new String[] {"BASIC:MONTHLY", " BASIC:MONTHLY", "BASIC:MONTHLY ", "\tBASIC:MONTHLY\t", "  BASIC:MONTHLY  "}) intentService.create(planIntent(s));

        assertThatThrownBy(() -> intentService.create(planIntent(" BASIC:MONTHLY "))).satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.RATE_LIMITED));
        assertThat(planIntents("BASIC:MONTHLY")).isEqualTo(5);

        // mal formada: el mismo 422 de antes, sin fila ni cupo gastado; otra referencia (anual) sigue pasando
        for (String bad : new String[] {"BASIC:monthly", "BASIC", "BASIC:MONTHLY:X"}) {
            assertThatThrownBy(() -> intentService.create(planIntent(bad))).satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION));
        }
        intentService.create(planIntent("BASIC:ANNUAL"));
        assertThat(planIntents("BASIC:ANNUAL")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(6);
    }

    // ------------------------------------------------------------------ liquidación

    @Test
    void activateCreatesActivePagoPluxSubscription() {
        PaidIntent p = paid("BASIC:MONTHLY", tx());
        UUID paymentId = purpose.fulfill(p);
        assertThat(paymentId).isNotNull();

        Sub s = current();
        assertThat(s.source()).isEqualTo(SubscriptionSource.PAGOPLUX);
        assertThat(s.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(s.paypalSubscriptionId()).isNull();
        assertThat(s.period()).isEqualTo(SubscriptionPeriod.MONTHLY);
        assertThat(s.planId()).isEqualTo(plans.byCode("BASIC").orElseThrow().id());
        assertThat(s.currentPeriodStart()).isCloseTo(p.paidAt(), within(10, ChronoUnit.SECONDS));
        assertThat(s.currentPeriodEnd()).isEqualTo(SubscriptionService.plus(s.currentPeriodStart(), SubscriptionPeriod.MONTHLY));
        assertThat(s.currentPeriodEnd()).isCloseTo(SubscriptionService.plus(p.paidAt(), SubscriptionPeriod.MONTHLY), within(10, ChronoUnit.SECONDS));
        assertThat(open()).hasSize(1);

        assertThat(entitlementService.current(t.tenantId()).planCode()).isEqualTo("BASIC");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.current.source")).isEqualTo("PAGOPLUX");
        assertThat(notices("billing.subscription-activated")).isEqualTo(1);
    }

    @Test
    void annualPaymentGrantsOneYear() {
        fulfill("PRO:ANNUAL", tx());
        Sub s = current();
        assertThat(s.period()).isEqualTo(SubscriptionPeriod.ANNUAL);
        assertThat(s.currentPeriodEnd()).isEqualTo(SubscriptionService.plus(s.currentPeriodStart(), SubscriptionPeriod.ANNUAL));
    }

    @Test
    void secondPaymentExtendsSameRow() {
        fulfill("BASIC:MONTHLY", tx());
        Sub first = current();
        superuser("UPDATE tenant_subscription SET expiring_notified_at = now() WHERE id = '" + first.id() + "'");
        assertThat(current().expiringNotifiedAt()).isNotNull();

        fulfill("BASIC:MONTHLY", tx());
        Sub after = current();
        assertThat(after.id()).isEqualTo(first.id());
        assertThat(open()).hasSize(1);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodEnd()).isEqualTo(SubscriptionService.plus(first.currentPeriodEnd(), SubscriptionPeriod.MONTHLY));
        assertThat(after.expiringNotifiedAt()).isNull();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE subscription_id = '" + first.id() + "' AND provider = 'PAGOPLUX'")).isEqualTo(2);
        assertThat(notices("billing.subscription-activated")).isEqualTo(1);   // la extensión no repite «plan activado»
    }

    @Test
    void payingAgainWithdrawsTheCancellationOfThePrepaidPlan() {
        fulfill("BASIC:MONTHLY", tx());
        Sub first = current();
        service.cancel(t.tenantId(), t.adminUserId(), null);
        Sub cancelled = current();
        assertThat(cancelled.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // lo pagado no se corta
        assertThat(cancelled.cancellation()).isNotNull();
        fulfill("BASIC:MONTHLY", tx());
        Sub after = current();
        assertThat(after.id()).isEqualTo(first.id());
        assertThat(after.cancelAtPeriodEnd()).isFalse();
        assertThat(after.cancellation()).isNull();
        assertThat(after.currentPeriodEnd()).isEqualTo(SubscriptionService.plus(first.currentPeriodEnd(), SubscriptionPeriod.MONTHLY));
    }

    @Test
    void lapsedRowIsExtendedFromNow() {
        fulfill("BASIC:MONTHLY", tx());
        Sub first = current();
        // vencida pero aún sin barrer: el periodo nuevo cuenta desde ahora, no desde el fin pasado
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '3 days' WHERE id = '" + first.id() + "'");
        Instant before = Instant.now();
        fulfill("BASIC:MONTHLY", tx());
        Sub after = subs.byId(first.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodEnd()).isCloseTo(SubscriptionService.plus(before, SubscriptionPeriod.MONTHLY), within(10, ChronoUnit.SECONDS));
    }

    @Test
    void couponOrManualSubscriptionIsSuperseded() {
        grantPlan(t.tenantId(), "BASIC");   // MANUAL
        Sub manual = current();
        assertThat(manual.source()).isEqualTo(SubscriptionSource.MANUAL);
        fulfill("PRO:MONTHLY", tx());
        assertThat(subs.byId(manual.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(current().source()).isEqualTo(SubscriptionSource.PAGOPLUX);
        assertThat(entitlementService.current(t.tenantId()).planCode()).isEqualTo("PRO");

        // cupón en otra institución
        UUID other = provision("ppxc").tenantId();
        UUID planId = plans.byCode("BASIC").orElseThrow().id();
        Instant now = Instant.now();
        Sub coupon = new Sub(UUID.randomUUID(), other, planId, SubscriptionPeriod.MONTHLY, SubscriptionSource.COUPON, SubscriptionStatus.ACTIVE, null,
                now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(20)), false, coupon(planId), null, null, null, null, now, now);
        subs.insert(coupon);
        PaidIntent p = new PaidIntent(UUID.randomUUID(), other, null, "PLAN", "BASIC:MONTHLY", plans.byCode("BASIC").orElseThrow().monthlyPriceCents(),
                tx(), "v", Instant.now());
        purpose.fulfill(p);
        assertThat(subs.byId(coupon.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        Sub granted = subs.currentOf(other, Instant.now()).orElseThrow();
        assertThat(granted.source()).isEqualTo(SubscriptionSource.PAGOPLUX);
        assertThat(granted.id()).isNotEqualTo(coupon.id());   // otra fila aunque el plan sea el mismo: el cupón no se extiende
    }

    // ------------------------------------------------------------------ checkout de PayPal sobre un prepago (Ruling I5)

    /** El checkout crea planes de PayPal perezosos en el catálogo global: se deja como lo sembró V42. */
    private void restoringCatalog(Runnable body) {
        try {
            body.run();
        } finally {
            superuser("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL");
        }
    }

    @Test
    void payPalCheckoutOverAPrepaidPeriodAheadIsRefused() {
        fulfill("BASIC:MONTHLY", tx());
        Sub prepaid = current();

        restoringCatalog(() -> {
            for (String plan : new String[] {"PRO", "BASIC"}) {
                assertThatThrownBy(() -> service.checkout(t.tenantId(), t.adminUserId(), plan, SubscriptionPeriod.MONTHLY)).satisfies(e -> {
                    assertState(e);
                    assertThat(((DomainException) e).properties()).containsEntry("reason", "PAGOPLUX_PREPAID")
                            .containsEntry("periodEnd", prepaid.currentPeriodEnd().toString());
                });
            }
        });

        // nada creado ni retirado: la fila prepago sigue siendo la única abierta, con su periodo
        assertThat(open()).extracting(Sub::id).containsExactly(prepaid.id());
        assertThat(current().currentPeriodEnd()).isEqualTo(prepaid.currentPeriodEnd());
    }

    @Test
    void payPalCheckoutAfterThePrepaidPeriodEndedIsAllowed() {
        fulfill("BASIC:MONTHLY", tx());
        Sub prepaid = current();
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 day' WHERE id = '" + prepaid.id() + "'");

        restoringCatalog(() -> assertThat(service.checkout(t.tenantId(), t.adminUserId(), "PRO", SubscriptionPeriod.MONTHLY).approveUrl()).isNotBlank());
    }

    @Test
    void payPalToPayPalUpgradeIsUnchanged() {
        livePayPal("BASIC");

        restoringCatalog(() -> assertThat(service.checkout(t.tenantId(), t.adminUserId(), "PRO", SubscriptionPeriod.MONTHLY).approveUrl()).isNotBlank());
    }

    @Test
    void pendingPayPalCheckoutIsClosedNotBlocking() {
        Instant now = Instant.now();
        Sub pending = new Sub(UUID.randomUUID(), t.tenantId(), plans.byCode("PRO").orElseThrow().id(), SubscriptionPeriod.MONTHLY, SubscriptionSource.PAYPAL,
                SubscriptionStatus.PENDING, "I-PEND-" + UUID.randomUUID(), now, null, null, false, null, null, null, null, null, now, now);
        subs.insert(pending);
        assertThat(quote("BASIC:MONTHLY").amountCents()).isPositive();   // un checkout de PayPal sin aprobar no cobra: no bloquea
        fulfill("BASIC:MONTHLY", tx());
        Sub closed = subs.byId(pending.id()).orElseThrow();
        assertThat(closed.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(closed.cancelAtPeriodEnd()).isTrue();   // si se aprueba después, la conciliación la ve «varada» y la da de baja en PayPal
        assertThat(current().source()).isEqualTo(SubscriptionSource.PAGOPLUX);
    }

    @Test
    void fulfillIsIdempotentByTransactionId() {
        PaidIntent p = paid("BASIC:MONTHLY", tx());
        UUID first = purpose.fulfill(p);
        Sub s = current();
        UUID again = purpose.fulfill(p);
        assertThat(again).isEqualTo(first);
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(open()).hasSize(1);
        assertThat(current().currentPeriodEnd()).isEqualTo(s.currentPeriodEnd());
        assertThat(notices("billing.subscription-activated")).isEqualTo(1);
    }

    /**
     * Dos {@code fulfill} solapados del mismo {@code transactionId} (el reintento de la liquidación con el primero aún en curso): se
     * retiene el bloqueo de la institución desde otra conexión hasta que ambos esperan en él, y se suelta. Un solo pago, una sola
     * extensión del periodo y el mismo id devuelto.
     */
    @Test
    void overlappingFulfillsForTheSameTransactionApplyOnce() throws Exception {
        fulfill("BASIC:MONTHLY", tx());
        Sub before = current();
        PaidIntent p = paid("BASIC:MONTHLY", tx());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = superuserConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_xact_lock(hashtextextended('billing:tenant:' || '" + t.tenantId() + "', 0))");
            }
            Callable<UUID> call = () -> purpose.fulfill(p);
            Future<UUID> a = pool.submit(call);
            Future<UUID> b = pool.submit(call);
            awaitAdvisoryWaiters(holder, 2);
            holder.commit();   // suelta el bloqueo: los dos compiten de verdad
            UUID ida = a.get(30, TimeUnit.SECONDS);
            UUID idb = b.get(30, TimeUnit.SECONDS);
            assertThat(ida).isEqualTo(idb).isNotNull();
        } finally {
            pool.shutdownNow();
        }
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        Sub after = current();
        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.currentPeriodEnd()).isEqualTo(SubscriptionService.plus(before.currentPeriodEnd(), SubscriptionPeriod.MONTHLY));
        assertThat(open()).hasSize(1);
    }

    private Connection superuserConnection() throws SQLException {
        return DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"));
    }

    /** Espera hasta que haya {@code n} esperas no concedidas en bloqueos asesores (las de los dos {@code fulfill}). */
    private static void awaitAdvisoryWaiters(Connection c, int n) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")) {
                rs.next();
                if (rs.getLong(1) >= n) return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Los dos fulfill no llegaron a esperar el bloqueo de la institución");
    }

    @Test
    void paymentHasNullPaypalSaleIdAndProvider() {
        PaidIntent p = paid("BASIC:MONTHLY", tx());
        UUID id = purpose.fulfill(p);
        Sub s = current();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE id = '" + id + "' AND provider = 'PAGOPLUX' AND external_ref = '" + p.transactionId()
                + "' AND paypal_sale_id IS NULL AND kind = 'PLATFORM_PLAN' AND status = 'COMPLETED' AND NOT late_charge AND amount_cents = " + p.amountCents()
                + " AND subscription_id = '" + s.id() + "' AND tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);
        // aparece en «Plan y pagos» con el código del plan
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.payments[0].id")).isEqualTo(id.toString());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.payments[0].planCode")).isEqualTo("BASIC");
    }

    @Test
    void periodEndsAndReconcilerExpiresAndNotifies() {
        fulfill("BASIC:MONTHLY", tx());
        Sub s = current();
        superuser("UPDATE tenant_subscription SET current_period_end = now() + interval '2 days' WHERE id = '" + s.id() + "'");
        reconciler.sweep();
        assertThat(subs.byId(s.id()).orElseThrow().expiringNotifiedAt()).isNotNull();
        assertThat(notices("billing.subscription-expiring")).isEqualTo(1);

        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '5 seconds' WHERE id = '" + s.id() + "'");
        entitlementService.invalidate(t.tenantId());
        reconciler.sweep();
        assertThat(subs.byId(s.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices("billing.subscription-expired")).isEqualTo(1);
        assertThat(entitlementService.current(t.tenantId()).planCode()).isEqualTo("FREE");
    }

    // ------------------------------------------------------------------ resumen y tarifa

    @Test
    void overviewExposesPagoPluxEnabled() {
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.pagoPluxEnabled")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.paypalConfigured")).isTrue();
        PagoPluxTestSettings.clear(settings, rootId);
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.pagoPluxEnabled")).isFalse();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.paypalConfigured")).isTrue();
    }

    @Test
    void estimateFeeUsesPagoPluxSettings() {
        assertThat(terms.estimateFeeCents("PAGOPLUX", 5000)).isEqualTo(230);   // 4 % de 5000 = 200, más 30
        assertThat(terms.estimateFeeCents("PAYPAL", 5000)).isEqualTo(terms.estimateProcessorFeeCents(5000));
        PagoPluxTestSettings.clear(settings, rootId);
        assertThat(terms.estimateFeeCents("PAGOPLUX", 5000)).isZero();   // sin ajustes: 0, sin lanzar
        assertThat(terms.estimateFeeCents("PAYPAL", 5000)).isEqualTo(terms.estimateProcessorFeeCents(5000));
    }
}
