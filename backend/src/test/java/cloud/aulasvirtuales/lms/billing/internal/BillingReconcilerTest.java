package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.RecordingPayPalHandler;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** El repaso recorre toda la tabla de suscripciones (global): las aserciones de avisos filtran siempre por la institución de la prueba. */
class BillingReconcilerTest extends BillingTestSupport {

    @Autowired BillingReconciler reconciler;
    @Autowired SubscriptionService service;
    @Autowired RecordingPayPalHandler recording;
    @Autowired cloud.aulasvirtuales.lms.tenancy.TenantLookup tenantLookup;

    /** El catálogo es global: el checkout crea planes de PayPal perezosos; cada prueba lo deja como lo sembró la migración. */
    @AfterEach
    void restoreCatalog() {
        superuser("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL");
    }

    private SubscriptionStore.Sub manual(String plan, SubscriptionStatus status, Instant end) {
        Instant now = Instant.now();
        SubscriptionStore.Sub s = new SubscriptionStore.Sub(UUID.randomUUID(), t.tenantId(), plans.byCode(plan).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.MANUAL, status, null, now.minus(Duration.ofDays(40)), now.minus(Duration.ofDays(40)), end, false, null, null, null, null, null, now, now);
        subs.insert(s);
        entitlementService.invalidate(t.tenantId());
        return s;
    }

    private SubscriptionStore.Sub sub(String id) { return subs.byId(UUID.fromString(id)).orElseThrow(); }

    private String checkout(String plan) {
        return TenantApi.json(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"" + plan + "\",\"period\":\"MONTHLY\"}"), "$.subscriptionId");
    }

    private String paypalIdOf(String id) { return sub(id).paypalSubscriptionId(); }

    private void activateAtPayPal(String id) {
        FakePayPal.get().activate(paypalIdOf(id));
        service.reconcile(sub(id));
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    private void backdate(String id, String set) { superuser("UPDATE tenant_subscription SET " + set + " WHERE id = '" + id + "'"); }

    private long notices(String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'");
    }

    @Test
    void expiredManualFallsToFreeKeepingUsersAndNotifies() {
        SubscriptionStore.Sub s = manual("STANDARD", SubscriptionStatus.ACTIVE, Instant.now().plus(Duration.ofDays(1)));
        for (int i = 1; i <= 30; i++) api.createUser(admin, "alumno" + i);   // con el plan STANDARD (tope 50) caben; en FREE (30, v2) ya no cabe otro
        backdate(s.id().toString(), "current_period_end = now() - interval '5 seconds'");
        entitlementService.invalidate(t.tenantId());
        reconciler.tick();
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.usedUsers")).isEqualTo(31);
        assertThat(api.post(admin, "/api/tenant/users", "{\"username\":\"alumno9\",\"email\":\"alumno9@x.test\",\"displayName\":\"Alumno Nueve\",\"password\":\"ClaveUser123\"}")
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(api.login("alumno3", "ClaveUser123")).isNotBlank();   // nadie pierde acceso (Review Focus 5)
        assertThat(subs.byId(s.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices("billing.subscription-expired")).isEqualTo(1);
    }

    @Test
    void expiringSoonIsNotifiedOnceAndPastDueBeyondGraceExpires() {
        manual("PRO", SubscriptionStatus.ACTIVE, Instant.now().plus(Duration.ofDays(5)));
        reconciler.tick();
        reconciler.tick();
        assertThat(notices("billing.subscription-expiring")).isEqualTo(1);
        var pastDue = manual("PRO", SubscriptionStatus.PAST_DUE, Instant.now().minus(Duration.ofDays(8)));
        reconciler.tick();
        assertThat(subs.byId(pastDue.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void stalePendingIsClosedLocallyWithoutAPayPalCancelAndOpenPayPalSubscriptionsAreReconciled() {
        String id = checkout("BASIC");
        backdate(id, "created_at = now() - interval '2 days'");
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        // APPROVAL_PENDING no cobra y PayPal no admite cancelarla: se cierra aquí sin pedir la baja
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("APPROVAL_PENDING");
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + paypalIdOf(id) + "/cancel")).isZero();

        String id2 = checkout("PRO");
        FakePayPal.get().activate(paypalIdOf(id2));   // aprobó pero el webhook no llegó
        reconciler.tick();
        assertThat(sub(id2).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    @Test
    void abandonedPendingIsClosedAfterTheSweepAndACouponCanThenBeRedeemed() {
        String id = checkout("BASIC");
        backdate(id, "created_at = now() - interval '25 hours'");
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(subs.openOf(t.tenantId())).isEmpty();
        var created = platformPost("/api/platform/billing/coupons", "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        trackCoupon(UUID.fromString(TenantApi.json(created, "$.id")));
        String code = TenantApi.json(created, "$.code");
        assertThat(api.post(admin, "/api/tenant/billing/coupon", "{\"code\":\"" + code + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
    }

    @Test
    void aLateApprovalOfAnAbandonedPendingIsCancelledAtPayPalByTheStrandedPath() {
        String id = checkout("BASIC");
        backdate(id, "created_at = now() - interval '25 hours'");
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        FakePayPal.get().activate(paypalIdOf(id));   // la persona aprueba el enlace viejo después del cierre local
        assertThat(api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
    }

    @Test
    void stalePendingThatThePersonApprovedLateIsActivatedNotCancelled() {
        String id = checkout("BASIC");
        backdate(id, "created_at = now() - interval '2 days'");
        FakePayPal.get().activate(paypalIdOf(id));
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("ACTIVE");
    }

    @Test
    void stalePendingThatPayPalNoLongerKnowsIsClosedLocally() {
        String id = checkout("BASIC");
        backdate(id, "created_at = now() - interval '2 days', paypal_subscription_id = 'I-GONE-" + t.slug() + "'");
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
    }

    @Test
    void stalePendingIsLeftAloneWhenPayPalCannotBeReadAndTheSweepDoesNotFail() {
        String id = checkout("BASIC");
        backdate(id, "created_at = now() - interval '2 days'");
        FakePayPal.get().failSubscriptionReads(true);
        assertThatCode(reconciler::tick).doesNotThrowAnyException();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(sub(id).cancelAtPeriodEnd()).isFalse();   // sin leer PayPal no se cancela a ciegas
        FakePayPal.get().failSubscriptionReads(false);
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
    }

    @Test
    void payPalPastDueBeyondGraceExpiresAndIsCancelledAtPayPal() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        FakePayPal.get().suspend(paypalIdOf(id));
        backdate(id, "status = 'PAST_DUE', current_period_end = now() - interval '8 days'");
        entitlementService.invalidate(t.tenantId());
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(notices("billing.subscription-expired")).isEqualTo(1);
    }

    @Test
    void payPalPastDueWithinGraceIsKept() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        FakePayPal.get().suspend(paypalIdOf(id));
        backdate(id, "status = 'PAST_DUE', current_period_end = now() - interval '2 days'");
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
    }

    @Test
    void payPalActiveFlaggedForCancellationExpiresOnceItsPeriodEnded() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        backdate(id, "cancel_at_period_end = true, current_period_end = now() - interval '1 hour'");
        entitlementService.invalidate(t.tenantId());
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(notices("billing.subscription-expired")).isEqualTo(1);
    }

    @Test
    void payPalPastDueWithStaleLocalEndButActiveAtPayPalIsRecoveredNotCancelled() {
        String id = checkout("BASIC");
        activateAtPayPal(id);   // PayPal ACTIVE con próximo cobro futuro; el webhook de recuperación se «perdió»
        backdate(id, "status = 'PAST_DUE', current_period_end = now() - interval '8 days'");
        entitlementService.invalidate(t.tenantId());
        reconciler.tick();
        SubscriptionStore.Sub after = sub(id);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancelAtPeriodEnd()).isFalse();
        assertThat(after.currentPeriodEnd()).isAfter(Instant.now());
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("ACTIVE");   // no se canceló un cobro vigente
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + paypalIdOf(id) + "/cancel")).isZero();
        assertThat(notices("billing.subscription-expired")).isZero();
    }

    @Test
    void dueFlaggedSubscriptionWhosePayPalCancelFailsStaysOpenAndFlaggedAndExpiresOnceOnRetry() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        backdate(id, "cancel_at_period_end = true, current_period_end = now() - interval '1 hour'");
        entitlementService.invalidate(t.tenantId());
        FakePayPal.get().failCancellation(true);
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(sub(id).cancelAtPeriodEnd()).isTrue();
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(notices("billing.subscription-expired")).isZero();

        FakePayPal.get().failCancellation(false);
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        reconciler.tick();
        assertThat(notices("billing.subscription-expired")).isEqualTo(1);
    }

    @Test
    void stalePastDueSuspendedAtPayPalWhoseCancelFailsIsFlaggedAndExpiredOnRetry() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        FakePayPal.get().suspend(paypalIdOf(id));
        backdate(id, "status = 'PAST_DUE', current_period_end = now() - interval '8 days'");
        FakePayPal.get().failCancellation(true);
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(sub(id).cancelAtPeriodEnd()).isTrue();
        assertThat(notices("billing.subscription-expired")).isZero();

        FakePayPal.get().failCancellation(false);
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(notices("billing.subscription-expired")).isEqualTo(1);
    }

    @Test
    void stalePastDueIsLeftAloneWhenPayPalCannotBeRead() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        backdate(id, "status = 'PAST_DUE', current_period_end = now() - interval '8 days'");
        FakePayPal.get().failSubscriptionReads(true);
        assertThatCode(reconciler::tick).doesNotThrowAnyException();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(sub(id).cancelAtPeriodEnd()).isFalse();
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("ACTIVE");
    }

    @Test
    void flaggedReplacedSubscriptionIsRetriedAtPayPalByTheSweep() {
        String basic = checkout("BASIC");
        activateAtPayPal(basic);
        String pro = checkout("PRO");
        FakePayPal.get().failCancellation(true);
        FakePayPal.get().activate(paypalIdOf(pro));
        service.reconcile(sub(pro));
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(sub(basic).cancelAtPeriodEnd()).isTrue();   // PayPal no confirmó la baja: sigue cobrando
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("ACTIVE");

        FakePayPal.get().failCancellation(false);
        reconciler.tick();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void aDowngradeTakingOverAtPeriodEndDoesNotSayTheInstitutionWentToFree() {
        String pro = checkout("PRO");
        activateAtPayPal(pro);
        String basic = checkout("BASIC");
        activateAtPayPal(basic);   // bajada aprobada: empieza al terminar PRO; PRO queda marcada
        assertThat(sub(basic).effectiveFrom()).isAfter(Instant.now());
        assertThat(notices("billing.subscription-activated")).isEqualTo(1);   // la aprobación de una bajada no dice «ya está en el plan Básico»
        // llega el fin del periodo de PRO: BASIC rige desde ese instante
        backdate(pro, "current_period_end = now() - interval '1 hour'");
        backdate(basic, "effective_from = now() - interval '1 hour'");
        entitlementService.invalidate(t.tenantId());
        reconciler.tick();
        assertThat(sub(pro).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(notices("billing.subscription-expired")).isZero();
        assertThat(notices("billing.subscription-activated")).isEqualTo(2);   // ahora sí: Básico tomó el relevo
    }

    @Test
    void aGiftWithAnApprovedContinuationIsNotAnnouncedAsEndingNorAsGoingToFree() {
        var created = platformPost("/api/platform/billing/coupons", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        trackCoupon(UUID.fromString(TenantApi.json(created, "$.id")));
        assertThat(api.post(admin, "/api/tenant/billing/coupon", "{\"code\":\"" + TenantApi.<String>json(created, "$.code") + "\"}").getResponse().getStatus()).isEqualTo(200);
        SubscriptionStore.Sub gift = subs.currentOf(t.tenantId(), Instant.now()).orElseThrow();
        String paid = checkout("BASIC");   // continuación: PayPal empieza a cobrar al terminar el cupón
        activateAtPayPal(paid);
        assertThat(sub(paid).effectiveFrom()).isAfter(Instant.now());
        // el cupón termina en 5 días (dentro del aviso de «vence pronto») y la continuación empieza entonces
        backdate(gift.id().toString(), "current_period_end = now() + interval '5 days'");
        backdate(paid, "effective_from = now() + interval '5 days'");
        reconciler.tick();
        assertThat(subs.byId(gift.id()).orElseThrow().expiringNotifiedAt()).isNotNull();   // marcado igualmente: no se reintenta
        assertThat(notices("billing.subscription-expiring")).isZero();
        // termina el cupón: rige la de PayPal
        backdate(gift.id().toString(), "current_period_end = now() - interval '1 hour'");
        backdate(paid, "effective_from = now() - interval '1 hour'");
        entitlementService.invalidate(t.tenantId());
        reconciler.tick();
        assertThat(subs.byId(gift.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices("billing.subscription-expired")).isZero();
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
    }

    @Test
    void flaggedSubscriptionsAreSweptBeforeOlderUnflaggedOnes() {
        String flagged = checkout("BASIC");
        String plain = checkout("PRO");
        backdate(flagged, "cancel_at_period_end = true, updated_at = now()");
        backdate(plain, "updated_at = now() - interval '30 days'");
        List<UUID> order = subs.openPayPal(10_000).stream().map(SubscriptionStore.Sub::id).toList();
        assertThat(order).contains(UUID.fromString(flagged), UUID.fromString(plain));
        assertThat(order.indexOf(UUID.fromString(flagged))).isLessThan(order.indexOf(UUID.fromString(plain)));
    }

    @Test
    void sweepIsSkippedWhileAnotherNodeHoldsTheGlobalLock() throws SQLException {
        SubscriptionStore.Sub s = manual("PRO", SubscriptionStatus.ACTIVE, Instant.now().plus(Duration.ofDays(1)));
        backdate(s.id().toString(), "current_period_end = now() - interval '5 seconds'");
        try (Connection other = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"))) {
            try (var st = other.createStatement()) { st.execute("SELECT pg_advisory_lock(hashtextextended('billing:reconcile', 0))"); }
            reconciler.tick();
            assertThat(subs.byId(s.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);   // otro nodo barre: este se salta
            try (var st = other.createStatement()) { st.execute("SELECT pg_advisory_unlock(hashtextextended('billing:reconcile', 0))"); }
        }
        reconciler.tick();
        assertThat(subs.byId(s.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
        reconciler.tick();   // y el bloqueo de sesión quedó libre: cualquier otra sesión puede tomarlo
        try (Connection other = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); var st = other.createStatement();
             var rs = st.executeQuery("SELECT pg_try_advisory_lock(hashtextextended('billing:reconcile', 0))")) {
            rs.next();
            assertThat(rs.getBoolean(1)).isTrue();
            // soltarlo aquí: al cerrar la conexión Postgres lo suelta de forma asíncrona y la prueba siguiente podría encontrarlo tomado
            try (var unlock = other.createStatement()) { unlock.execute("SELECT pg_advisory_unlock(hashtextextended('billing:reconcile', 0))"); }
        }
    }

    /** El tic rápido de bajas pendientes llama a los manejadores bajo el mismo candado de sesión que el repaso y lo suelta al terminar. */
    @Test
    void theCancelRetryTickRunsTheHandlersUnderTheReconcileLock() throws SQLException {
        recording.reset();
        try (Connection other = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"))) {
            try (var st = other.createStatement()) { st.execute("SELECT pg_advisory_lock(hashtextextended('billing:reconcile', 0))"); }
            reconciler.retryCancels();
            assertThat(recording.cancelRetries()).isZero();   // otro nodo tiene el candado: este se salta
            try (var st = other.createStatement()) { st.execute("SELECT pg_advisory_unlock(hashtextextended('billing:reconcile', 0))"); }
        }
        reconciler.retryCancels();
        assertThat(recording.cancelRetries()).isEqualTo(1);
        assertThat(recording.sweeps()).isZero();   // solo reintenta bajas: el repaso completo sigue cada 6 h
        try (Connection other = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); var st = other.createStatement();
             var rs = st.executeQuery("SELECT pg_try_advisory_lock(hashtextextended('billing:reconcile', 0))")) {
            rs.next();
            assertThat(rs.getBoolean(1)).isTrue();
            // soltarlo aquí: al cerrar la conexión Postgres lo suelta de forma asíncrona y la prueba siguiente podría encontrarlo tomado
            try (var unlock = other.createStatement()) { unlock.execute("SELECT pg_advisory_unlock(hashtextextended('billing:reconcile', 0))"); }
        }
    }
    /**
     * Cobros tardíos sin reembolsar (de cualquier tipo): el tic rápido los reembolsa con la clave «late-» + venta. Con PayPal caído
     * (5xx) la pasada se detiene tras 5 caídas seguidas (no sostiene el candado compartido); el resto espera al siguiente tic.
     */
    @Test
    void theRetryTickRefundsLateChargesAndStopsAfterFiveConsecutivePayPalFailures() {
        List<String> sales = new java.util.ArrayList<>();
        for (int i = 0; i < 7; i++) {
            String sale = "SALE-LT-" + UUID.randomUUID();
            sales.add(sale);
            superuser(("INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, paypal_sale_id, status, paid_at, late_charge)"
                    + " VALUES ('%s', '%s', 'PLATFORM_PLAN', 2000, '%s', 'COMPLETED', now() - interval '%d minutes', true)").formatted(UUID.randomUUID(), t.tenantId(), sale, 10 - i));
        }
        FakePayPal.get().refundOutage(true);   // 503: caída de PayPal
        reconciler.retryCancels();
        assertThat(FakePayPal.get().count("POST", "/v1/payments/sale/")).isEqualTo(5);
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "' AND status = 'COMPLETED'")).isEqualTo(7);
        FakePayPal.get().refundOutage(false);
        reconciler.retryCancels();
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "' AND status = 'REFUNDED'")).isEqualTo(7);
        for (String sale : sales) {
            assertThat(FakePayPal.get().refundIds(sale)).hasSize(1);
            assertThat(FakePayPal.get().refundRequestIds(sale)).containsOnly("late-" + sale);
        }
        long calls = FakePayPal.get().count("POST", "/v1/payments/sale/");
        reconciler.retryCancels();   // ya reembolsados: no se vuelve a llamar a PayPal
        assertThat(FakePayPal.get().count("POST", "/v1/payments/sale/")).isEqualTo(calls);
    }
    /**
     * Red de seguridad del oyente de la suspensión (y relleno de las ya suspendidas al desplegar): una institución SUSPENDED cuyo plan
     * no tiene la baja pedida (el evento se perdió) la recibe en el siguiente repaso, con origen TENANT_SUSPENDED; un segundo repaso no
     * repite nada. Se llama al barrido directamente: {@code tick()} se omite en silencio si el tic programado tiene el candado.
     */
    @Test
    void aSuspendedTenantWhosePlanHasNoCancelGetsItOnTheNextSweepAndOnlyOnce() {
        String id = checkout("BASIC");
        activateAtPayPal(id);
        superuser("UPDATE tenant SET status = 'SUSPENDED' WHERE id = '" + t.tenantId() + "'");   // sin pasar por setStatus: no hay evento
        tenantLookup.evict(t.tenantId());
        assertThat(sub(id).cancellation()).isNull();

        reconciler.sweep();

        SubscriptionStore.Sub after = sub(id);
        assertThat(after.cancellation()).isNotNull();
        assertThat(after.cancellation().origin()).isEqualTo(cloud.aulasvirtuales.lms.billing.CancelOrigin.TENANT_SUSPENDED);
        assertThat(after.cancellation().pending()).isFalse();
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // conserva su periodo pagado
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        String cancelPath = "/v1/billing/subscriptions/" + paypalIdOf(id) + "/cancel";
        assertThat(FakePayPal.get().count("POST", cancelPath)).isEqualTo(1);

        reconciler.sweep();   // ya pedida y confirmada: nada que repetir

        assertThat(FakePayPal.get().count("POST", cancelPath)).isEqualTo(1);
        assertThat(sub(id).cancellation().requestedAt()).isEqualTo(after.cancellation().requestedAt());
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /** Cinco ventas que PayPal rechaza siempre (4xx) a la cabeza de la cola no detienen la pasada: la sexta se reembolsa en el mismo tic. */
    @Test
    void lateChargesThatPayPalRefusesNeverBlockTheNewerOnes() {
        List<String> sales = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String sale = "SALE-LR-" + UUID.randomUUID();
            sales.add(sale);
            superuser(("INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, paypal_sale_id, status, paid_at, late_charge)"
                    + " VALUES ('%s', '%s', 'PLATFORM_PLAN', 2000, '%s', 'COMPLETED', now() - interval '%d minutes', true)").formatted(UUID.randomUUID(), t.tenantId(), sale, 10 - i));
            if (i < 5) FakePayPal.get().refuseRefund(sale);
        }
        reconciler.retryCancels();
        for (int i = 0; i < 5; i++) {
            assertThat(FakePayPal.get().refundRequestIds(sales.get(i))).hasSize(1);
            assertThat(FakePayPal.get().refundIds(sales.get(i))).isEmpty();
        }
        assertThat(FakePayPal.get().refundIds(sales.get(5))).hasSize(1);
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE paypal_sale_id = '" + sales.get(5) + "' AND status = 'REFUNDED'")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "' AND status = 'COMPLETED'")).isEqualTo(5);
    }
}
