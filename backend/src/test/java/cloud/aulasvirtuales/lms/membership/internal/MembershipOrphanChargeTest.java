package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SaleRecovery;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingReconciler;
import cloud.aulasvirtuales.lms.billing.internal.PayPalEventStore;
import cloud.aulasvirtuales.lms.billing.internal.PayPalWebhookService;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Cobro huérfano de PayPal: la persona aprueba tarde una suscripción cuya fila local ya se cerró sin llegar a tener periodo ni baja
 * (CANCELLED por el barrido de 24 h o por el cambio a PagoPlux) y PayPal cobra el primer ciclo en el acto. Nunca fue miembro, así que
 * ese cobro no puede ser legítimo: se registra como cobro tardío (sin asientos), se reembolsa entero con la clave {@code late-<venta>}
 * y se vuelve a pedir la baja en PayPal. La fila no se reabre. Las pruebas de regresión de abajo fijan lo que NO cambia: la primera
 * venta de una PENDING abierta, la renovación de una ACTIVE y las filas cerradas que sí tuvieron periodo.
 *
 * <p>La última sección es la carrera contraria (R6): el cobro legítimo se registra sobre la PENDING antes de que un camino de cierre
 * (que leyó APPROVAL_PENDING) tome el bloqueo de la fila; {@code closeNow} ya no la cierra y la conciliación posterior la activa.
 */
class MembershipOrphanChargeTest extends MembershipTestSupport {

    private static final String ORPHAN_REASON = "Membresía no vigente";
    private static final Duration GRACE = Duration.ofDays(7);

    @Autowired BillingReconciler reconciler;
    @Autowired LedgerService ledger;
    @Autowired Memberships memberships;
    @Autowired PayPalEventStore eventStore;
    @Autowired SaleRecovery sales;

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    // ------------------------------------------------------------------ utilidades

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private MemberSub sub(String id) { return memberSubs.byId(UUID.fromString(id)).orElseThrow(); }

    private void ageRow(UUID id, String interval) {
        superuser("UPDATE member_subscription SET created_at = now() - interval '" + interval + "' WHERE id = '" + id + "'");
    }

    /** Alta pública sin aprobar a tiempo: el barrido de 24 h cierra la PENDING (sin periodo ni baja) y borra la cuenta que creó el alta. */
    private MemberSub closedBySweep(String username) {
        MemberSub s = pendingPaid(username);
        ageRow(s.id(), "25 hours");
        reconciler.tick();
        return assertClosedWithoutPeriod(s);
    }

    /** Alta con sesión (la cuenta ya existía) sin aprobar a tiempo, cerrada por el mismo barrido. */
    private MemberSub signedInClosedBySweep(String username) {
        api.createUser(admin, username);
        String token = api.login(username, "ClaveUser123");
        MemberSub s = sub(TenantApi.json(api.post(token, "/api/tenant/membership/join", "{}"), "$.subscriptionId"));
        ageRow(s.id(), "25 hours");
        reconciler.tick();
        return assertClosedWithoutPeriod(s);
    }

    private MemberSub assertClosedWithoutPeriod(MemberSub s) {
        MemberSub closed = reload(s);
        assertThat(closed.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(closed.currentPeriodEnd()).isNull();
        assertThat(closed.cancellation()).isNull();
        return closed;
    }

    /** La persona aprueba tarde en PayPal: la suscripción pasa a ACTIVE (y PayPal cobra el primer ciclo). */
    private void approvedLate(MemberSub s) { FakePayPal.get().activate(s.paypalSubscriptionId()); }

    /** Venta nueva declarada en PayPal (la que se reembolsará). */
    private String newSale() {
        String saleId = "SALE-O-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "15.00");
        return saleId;
    }

    /** Cuerpo de PAYMENT.SALE.COMPLETED con tarifa; con {@code createTime} nulo el evento no trae fecha de cobro. */
    private String saleBody(MemberSub s, String saleId, String createTime) {
        return "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"15.00\",\"currency\":\"USD\"},\"transaction_fee\":{\"value\":\"0.84\",\"currency\":\"USD\"}%s}"
                .formatted(saleId, s.paypalSubscriptionId(), createTime == null ? "" : ",\"create_time\":\"" + createTime + "\"");
    }

    private int saleWebhook(String eventId, MemberSub s, String saleId, String createTime) {
        return webhook(eventId, "PAYMENT.SALE.COMPLETED", saleBody(s, saleId, createTime)).getResponse().getStatus();
    }

    private static String newEventId() { return "WH-O-" + UUID.randomUUID(); }

    private int activated(MemberSub s) {
        return webhook("BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}").getResponse().getStatus();
    }

    private long paymentsWhere(MemberSub s, String condition) {
        return superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "' AND " + condition);
    }

    private long ledgerEntriesOfTenant() { return superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "'"); }

    /** Asientos de la membresía de un tipo e importe dados. */
    private long entries(MemberSub s, String kind, long amountCents) {
        return superuserCount("SELECT count(*) FROM ledger_entry e JOIN billing_payment p ON p.id = e.payment_id WHERE p.member_subscription_id = '"
                + s.id() + "' AND e.kind = '" + kind + "' AND e.amount_cents = " + amountCents);
    }

    /**
     * El cobro huérfano en su forma final: pago tardío reembolsado entero (clave {@code late-<venta>}, sin importe en el cuerpo), ni un
     * asiento en el libro mayor, la suscripción cancelada en PayPal con el motivo de una fila no vigente y la fila local intacta
     * (CANCELLED, sin periodo, sin baja, sin acceso).
     */
    private void assertRefundedAndNeverCredited(MemberSub s, String saleId) {
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "'")).isEqualTo(1);
        assertThat(paymentsWhere(s, "late_charge AND paypal_sale_id = '" + saleId + "' AND kind = 'MEMBERSHIP' AND amount_cents = 1500 AND status = 'REFUNDED'"
                + " AND refunded_at IS NOT NULL AND fee_cents IS NULL AND commission_cents IS NULL")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "' AND kind IN ('SALE','PROCESSOR_FEE','SALE_COMMISSION')")).isZero();
        assertThat(ledgerEntriesOfTenant()).isZero();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 0));
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).containsOnly("late-" + saleId);
        assertThat(FakePayPal.get().refundBody(saleId)).isEqualTo("{}");   // reembolso total: sin importe
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(FakePayPal.get().cancelReasons(s.paypalSubscriptionId())).isNotEmpty().containsOnly(ORPHAN_REASON);
        MemberSub after = reload(s);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.CANCELLED);   // nunca se reabre
        assertThat(after.currentPeriodStart()).isNull();
        assertThat(after.currentPeriodEnd()).isNull();
        assertThat(after.cancellation()).isNull();
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
    }

    /** Pendientes de la lista «Bajas pendientes» de la plataforma para esta institución: tipo y suscripción. */
    private List<String> pendingKinds() {
        MvcTestResult r = platformGet("/api/platform/billing/pending-cancellations");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        return TenantApi.json(r, "$[?(@.tenantId=='" + t.tenantId() + "')].kind");
    }

    private List<String> pendingSubscriptions() {
        return TenantApi.json(platformGet("/api/platform/billing/pending-cancellations"), "$[?(@.tenantId=='" + t.tenantId() + "')].subscriptionId");
    }

    /** Los WARN de {@link MemberSubscriptionService} mientras corre la acción. */
    private static List<String> warnings(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(MemberSubscriptionService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
    }

    // ------------------------------------------------------------------ el cobro huérfano

    /** Alta pública cerrada por el barrido de 24 h: la venta posterior se reembolsa entera y no entra en el libro mayor. */
    @Test
    void anApprovedLateSubscriptionOfAClosedPendingRowIsRefundedAndNeverCredited() {
        MemberSub s = closedBySweep("huerfano1");
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + s.userId() + "'")).isZero();   // la cuenta del alta ya se borró
        approvedLate(s);
        String saleId = newSale();
        String eventId = newEventId();

        assertThat(saleWebhook(eventId, s, saleId, Instant.now().toString())).isEqualTo(200);

        assertThat(eventStore.errorOf(eventId)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
        assertRefundedAndNeverCredited(s, saleId);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + s.userId() + "'")).isZero();   // y no se recrea
        assertThat(notices("membership.welcome")).isZero();
        assertThat(notices("membership.member-joined")).isZero();
    }

    /** Alta con sesión cerrada por el barrido: la cuenta (que ya existía) sigue como estaba; el cobro se reembolsa igual. */
    @Test
    void anApprovedLateSubscriptionOfASignedInPendingRowClosedBySweepIsRefundedToo() {
        MemberSub s = signedInClosedBySweep("huerfano1s");
        approvedLate(s);
        String saleId = newSale();
        String eventId = newEventId();

        assertThat(saleWebhook(eventId, s, saleId, Instant.now().toString())).isEqualTo(200);

        assertThat(eventStore.errorOf(eventId)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
        assertRefundedAndNeverCredited(s, saleId);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + s.userId() + "'")).isEqualTo(1);
    }

    /** La PENDING de PayPal que se retiró al cambiar a PagoPlux: su cobro tardío se reembolsa y la fila de PagoPlux sigue PENDING. */
    @Test
    void anApprovedLateSubscriptionOfAPendingRowClosedBySwitchingToPagoPluxIsRefundedToo() {
        PagoPluxTestSettings.configure(settings, rootId);
        try {
            String email = "huerfano1p@x.test";
            MemberSub s = sub(TenantApi.json(publicJoin(email, null), "$.subscriptionId"));
            ageRow(s.id(), "16 minutes");
            MvcTestResult switched = publicJoin(email, "PAGOPLUX");
            assertThat(switched.getResponse().getStatus()).isEqualTo(200);
            String pagoPlux = TenantApi.json(switched, "$.subscriptionId");
            assertClosedWithoutPeriod(s);
            assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel")).isZero();   // se retiró sin baja allí
            approvedLate(s);
            String saleId = newSale();
            String eventId = newEventId();

            assertThat(saleWebhook(eventId, s, saleId, Instant.now().toString())).isEqualTo(200);

            assertThat(eventStore.errorOf(eventId)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
            assertRefundedAndNeverCredited(s, saleId);
            assertThat(sub(pagoPlux).status()).isEqualTo(SubscriptionStatus.PENDING);   // la de PagoPlux ni se toca
        } finally {
            PagoPluxTestSettings.clear(settings, rootId);
        }
    }

    private MvcTestResult publicJoin(String email, String provider) {
        String p = provider == null ? "" : ",\"provider\":\"" + provider + "\"";
        return mvc.post().uri("/api/public/membership/join").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"Socia\",\"email\":\"%s\",\"password\":\"ClaveSocia123\",\"locale\":\"es\"%s}".formatted(email, p)).exchange();
    }

    /**
     * Idempotencia (el mismo evento, otro evento con la misma venta, el repaso de ventas) y orden de los eventos: la activación antes o
     * después de la venta termina igual, con un solo pago y un solo reembolso.
     */
    @Test
    void theOrphanChargeIsIdempotentAndOrderOfEventsDoesNotMatter() {
        // la venta primero, la activación después (y repetida)
        MemberSub first = closedBySweep("huerfano2a");
        approvedLate(first);
        String saleA = newSale();
        String eventA = newEventId();
        assertThat(saleWebhook(eventA, first, saleA, Instant.now().toString())).isEqualTo(200);
        assertThat(saleWebhook(eventA, first, saleA, Instant.now().toString())).isEqualTo(200);   // el mismo evento: no se reprocesa
        String sameSale = newEventId();
        assertThat(saleWebhook(sameSale, first, saleA, Instant.now().toString())).isEqualTo(200);   // otro evento, misma venta
        assertThat(eventStore.errorOf(sameSale)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
        assertThat(activated(first)).isEqualTo(200);
        assertThat(activated(first)).isEqualTo(200);
        assertRefundedAndNeverCredited(first, saleA);
        assertThat(FakePayPal.get().refundRequestIds(saleA)).hasSize(1);   // ningún reenvío volvió a pedir el reembolso

        // la activación primero (el repaso retira la suscripción), la venta después
        MemberSub second = closedBySweep("huerfano2b");
        approvedLate(second);
        assertThat(activated(second)).isEqualTo(200);
        assertThat(FakePayPal.get().subscription(second.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        String saleB = newSale();
        String eventB = newEventId();
        assertThat(saleWebhook(eventB, second, saleB, Instant.now().toString())).isEqualTo(200);
        assertThat(eventStore.errorOf(eventB)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
        assertRefundedAndNeverCredited(second, saleB);
        assertThat(FakePayPal.get().refundRequestIds(saleB)).hasSize(1);

        // el repaso de ventas ya la encuentra registrada: no la vuelve a procesar
        FakePayPal.get().charged(second.paypalSubscriptionId(), saleB, "15.00", "0.84", Instant.now().minusSeconds(30));
        assertThat(sales.recover(second.paypalSubscriptionId())).isZero();
        assertRefundedAndNeverCredited(second, saleB);
    }

    /** Una venta sin fecha de cobro legible sigue siendo huérfana: el estado de la fila decide, nunca la fecha. */
    @Test
    void anOrphanChargeWithAnUnreadablePaidAtIsStillOrphan() {
        MemberSub s = closedBySweep("huerfano3");
        approvedLate(s);

        String withoutDate = newSale();
        String eventId = newEventId();
        assertThat(saleWebhook(eventId, s, withoutDate, null)).isEqualTo(200);   // el evento no trae create_time: paidAtKnown = false
        assertThat(eventStore.errorOf(eventId)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
        assertRefundedAndNeverCredited(s, withoutDate);

        String garbage = newSale();
        assertThat(saleWebhook(newEventId(), s, garbage, "no es una fecha")).isEqualTo(200);   // create_time ilegible
        assertRefundedAndNeverCredited(s, garbage);

        String direct = newSale();   // la misma venta tal como la deja parseSale: hora de llegada y marcada sin fecha
        assertThat(lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(direct, 1500, Instant.now(), 84, false))).isEqualTo(MemberSubscriptionService.ORPHAN_CHARGE);
        assertRefundedAndNeverCredited(s, direct);

        String old = newSale();   // y una fecha legible muy anterior al cierre tampoco la salva
        assertThat(saleWebhook(newEventId(), s, old, Instant.now().minus(Duration.ofDays(3)).toString())).isEqualTo(200);
        assertRefundedAndNeverCredited(s, old);
    }

    /**
     * El reembolso falla (422) o PayPal cae (503): el pago queda tardío sin reembolsar, aparece en «Bajas pendientes», el tic lo
     * reintenta con la misma clave hasta lograrlo y un PAYMENT.SALE.REFUNDED posterior se absorbe sin mover el libro mayor.
     */
    @Test
    void aFailedOrphanRefundStaysPendingAndIsRetriedByTheTick() {
        MemberSub s = closedBySweep("huerfano4");
        approvedLate(s);
        String saleId = newSale();
        String key = "late-" + saleId;
        FakePayPal.get().failRefund(true);

        assertThat(saleWebhook(newEventId(), s, saleId, Instant.now().toString())).isEqualTo(200);   // nunca falla el webhook

        assertThat(paymentsWhere(s, "late_charge AND paypal_sale_id = '" + saleId + "' AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(FakePayPal.get().refundIds(saleId)).isEmpty();
        assertThat(FakePayPal.get().refundRequestIds(saleId)).containsExactly(key);
        assertThat(ledgerEntriesOfTenant()).isZero();
        assertThat(pendingKinds()).containsExactly("LATE_CHARGE");
        assertThat(pendingSubscriptions()).containsExactly(s.id().toString());

        FakePayPal.get().failRefund(false);
        FakePayPal.get().refundOutage(true);
        reconciler.retryCancels();   // PayPal caído: sigue pendiente
        assertThat(paymentsWhere(s, "late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).hasSize(2).containsOnly(key);
        assertThat(pendingKinds()).containsExactly("LATE_CHARGE");

        FakePayPal.get().refundOutage(false);
        reconciler.retryCancels();   // PayPal vuelve: se reembolsa con la misma clave
        assertThat(paymentsWhere(s, "late_charge AND status = 'REFUNDED' AND refunded_at IS NOT NULL")).isEqualTo(1);
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).hasSize(3).containsOnly(key);
        assertThat(pendingKinds()).isEmpty();
        reconciler.retryCancels();   // ya reembolsado: no se vuelve a pedir
        assertThat(FakePayPal.get().refundRequestIds(saleId)).hasSize(3);

        // PayPal avisa del reembolso: se absorbe, sin asientos ni aviso al miembro
        String refundEvent = newEventId();
        assertThat(webhook(refundEvent, "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"15.00\"}}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(refundEvent)).contains(PayPalWebhookService.LATE_CHARGE_ABSORBED);
        assertThat(ledgerEntriesOfTenant()).isZero();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 0));
        assertThat(notices("membership.refund")).isZero();
        assertRefundedAndNeverCredited(s, saleId);
    }

    /**
     * La baja que se vuelve a pedir tras el reembolso falla: no lanza (el webhook responde 200, el reembolso ya está hecho), y el
     * siguiente cobro de esa suscripción también es huérfano y se reembolsa con su propia clave; la conciliación acaba retirándola.
     */
    @Test
    void aFailedCancelAfterTheOrphanRefundDoesNotThrowAndTheNextChargeIsOrphanToo() {
        MemberSub s = closedBySweep("huerfano5");
        approvedLate(s);
        FakePayPal.get().failCancellation(true);
        String first = newSale();

        assertThat(saleWebhook(newEventId(), s, first, Instant.now().toString())).isEqualTo(200);

        assertThat(paymentsWhere(s, "late_charge AND paypal_sale_id = '" + first + "' AND status = 'REFUNDED'")).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(first)).containsExactly("late-" + first);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");   // PayPal no la dio de baja
        assertThat(FakePayPal.get().cancelReasons(s.paypalSubscriptionId())).containsExactly(ORPHAN_REASON);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);

        String second = newSale();   // PayPal cobra otro ciclo: otra venta, otro pago, otro reembolso
        String secondEvent = newEventId();
        assertThat(saleWebhook(secondEvent, s, second, Instant.now().plus(Duration.ofDays(30)).toString())).isEqualTo(200);

        assertThat(eventStore.errorOf(secondEvent)).contains(MemberSubscriptionService.ORPHAN_CHARGE);
        assertThat(paymentsWhere(s, "late_charge AND status = 'REFUNDED'")).isEqualTo(2);
        assertThat(paymentsWhere(s, "NOT late_charge")).isZero();
        assertThat(FakePayPal.get().refundRequestIds(second)).containsExactly("late-" + second);
        assertThat(FakePayPal.get().refundIds(first)).hasSize(1);
        assertThat(FakePayPal.get().refundIds(second)).hasSize(1);
        assertThat(ledgerEntriesOfTenant()).isZero();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 0));
        assertThat(FakePayPal.get().cancelReasons(s.paypalSubscriptionId())).hasSize(2).containsOnly(ORPHAN_REASON);

        FakePayPal.get().failCancellation(false);   // PayPal vuelve: la conciliación posterior la retira
        assertThat(activated(s)).isEqualTo(200);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(reload(s).currentPeriodEnd()).isNull();
    }

    /**
     * Como el cobro tardío por baja, el huérfano no necesita los cargos: con la consulta de la comisión rota (que da 500 a una venta
     * legítima y deja a PayPal reintentando) el huérfano se reembolsa igual en esta misma entrega.
     */
    @Test
    void anOrphanChargeNeverNeedsTheCommissionLookup() {
        MemberSub s = closedBySweep("huerfano7");
        approvedLate(s);
        String saleId = newSale();
        superuser("INSERT INTO platform_setting (key, value_plain) VALUES ('" + SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT + "', 'roto')"
                + " ON CONFLICT (key) DO UPDATE SET value_plain = 'roto', value_cipher = NULL");
        try {
            assertThat(saleWebhook(newEventId(), s, saleId, Instant.now().toString())).isEqualTo(200);
        } finally {
            settings.clear(rootId, SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT);
        }
        assertRefundedAndNeverCredited(s, saleId);
    }

    /** Visibilidad: el aviso lleva solo ids (venta, membresía, institución); nunca correo, nombre ni importe. */
    @Test
    void theOrphanWarningCarriesOnlyIds() {
        MemberSub s = closedBySweep("huerfano6");
        approvedLate(s);
        String saleId = newSale();

        List<String> warnings = warnings(() -> assertThat(saleWebhook(newEventId(), s, saleId, Instant.now().toString())).isEqualTo(200));

        assertThat(warnings).anySatisfy(m -> assertThat(m).contains(saleId).contains(s.id().toString()).contains(t.tenantId().toString()));
        for (String m : warnings) {
            String withoutIds = m.replace(saleId, "").replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "");
            assertThat(withoutIds).doesNotContain("@").doesNotContain("x.test").doesNotContain("Socio").doesNotContain("15.00").doesNotContain("1500").doesNotContain("0.84");
        }
    }

    // ------------------------------------------------------------------ lo que no cambia

    /** La primera venta de una PENDING abierta (llega antes que la activación) se acredita y la conciliación activa la fila. */
    @Test
    void aFirstSaleOfAnOpenPendingRowIsStillCreditedAndActivates() {
        MemberSub s = pendingPaid("guarda1");
        approvedLate(s);   // aprobada a tiempo: PayPal cobra y la venta llega antes que BILLING.SUBSCRIPTION.ACTIVATED
        String saleId = newSale();
        String eventId = newEventId();

        assertThat(saleWebhook(eventId, s, saleId, Instant.now().toString())).isEqualTo(200);

        assertThat(eventStore.errorOf(eventId)).isEmpty();   // sin nota: venta normal
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "' AND NOT late_charge AND status = 'COMPLETED' AND fee_cents = 84 AND commission_cents = 150")).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(entries(s, LedgerService.PROCESSOR_FEE, -84)).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE_COMMISSION, -150)).isEqualTo(1);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1266));
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        MemberSub active = reload(s);
        assertThat(active.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(active.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(29)));
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(FakePayPal.get().cancelReasons(s.paypalSubscriptionId())).isEmpty();
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
    }

    /** La renovación de una ACTIVE se acredita como siempre. */
    @Test
    void aRenewalOfAnActiveRowIsStillCredited() {
        MemberSub s = activeMember("guarda2");
        String saleId = newSale();
        String eventId = newEventId();

        assertThat(saleWebhook(eventId, s, saleId, Instant.now().toString())).isEqualTo(200);

        assertThat(eventStore.errorOf(eventId)).isEmpty();
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "' AND NOT late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(entries(s, LedgerService.PROCESSOR_FEE, -84)).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE_COMMISSION, -150)).isEqualTo(1);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1266));
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");
    }

    private void periodEndsNow(MemberSub s) {
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + s.id() + "'");
    }

    /**
     * Una fila cerrada que SÍ tuvo periodo conserva las reglas de hoy (no es huérfana): el cobro posterior a la baja es tardío («cobro
     * tardío», no «huérfano»); la renovación legítima que reabre una EXPIRED sigue reabriéndola; y un cobro que llega a una vencida por
     * la gracia, sin baja, se acredita como siempre.
     */
    @Test
    void aClosedRowThatHadAPeriodKeepsTodaysRules() {
        // (a) EXPIRED con la baja pedida y un cobro posterior a ella: cobro tardío por baja pedida
        MemberSub cancelled = activeMember("guarda3a");
        periodEndsNow(cancelled);
        lifecycle.cancelByMember(t.tenantId(), cancelled.userId(), null);
        lifecycle.expireIfDue(reload(cancelled), GRACE);
        assertThat(reload(cancelled).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(cancelled).currentPeriodEnd()).isNotNull();
        String lateSale = newSale();
        String lateEvent = newEventId();
        assertThat(saleWebhook(lateEvent, cancelled, lateSale, Instant.now().plusSeconds(1).toString())).isEqualTo(200);
        assertThat(eventStore.errorOf(lateEvent)).contains(MemberSubscriptionService.LATE_CHARGE);
        assertThat(paymentsWhere(cancelled, "late_charge AND paypal_sale_id = '" + lateSale + "' AND status = 'REFUNDED'")).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(lateSale)).containsExactly("late-" + lateSale);
        assertThat(entries(cancelled, LedgerService.SALE, 1500)).isZero();
        assertThat(reload(cancelled).status()).isEqualTo(SubscriptionStatus.EXPIRED);   // nunca se reabre

        // (b) EXPIRED cuya renovación legítima (cobrada antes de la baja) aparece después: se reabre con su periodo y su asiento
        MemberSub renewed = activeMember("guarda3b");
        periodEndsNow(renewed);
        Instant renewal = reload(renewed).currentPeriodEnd();
        lifecycle.cancelByMember(t.tenantId(), renewed.userId(), null);
        lifecycle.expireIfDue(reload(renewed), GRACE);
        assertThat(reload(renewed).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        String renewalSale = "SALE-O-" + UUID.randomUUID();
        FakePayPal.get().charged(renewed.paypalSubscriptionId(), renewalSale, "15.00", "0.80", renewal);
        assertThat(sales.recover(renewed.paypalSubscriptionId())).isEqualTo(1);
        MemberSub reopened = reload(renewed);
        assertThat(reopened.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(reopened.cancelAtPeriodEnd()).isTrue();
        assertThat(reopened.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        assertThat(paymentsWhere(renewed, "paypal_sale_id = '" + renewalSale + "' AND NOT late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(entries(renewed, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(renewalSale)).isEmpty();
        assertThat(memberships.isActiveMember(t.tenantId(), renewed.userId())).isTrue();

        // (c) EXPIRED por la gracia de un pago fallido (sin baja pedida): un cobro que llega después se acredita, la fila sigue vencida
        MemberSub grace = activeMember("guarda3c");
        FakePayPal.get().suspend(grace.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + grace.paypalSubscriptionId() + "\"}");
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '8 days' WHERE id = '" + grace.id() + "'");
        reconciler.tick();
        MemberSub expired = reload(grace);
        assertThat(expired.status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(expired.cancellation()).isNull();
        assertThat(expired.currentPeriodEnd()).isNotNull();
        String graceSale = newSale();
        String graceEvent = newEventId();
        assertThat(saleWebhook(graceEvent, grace, graceSale, Instant.now().toString())).isEqualTo(200);
        assertThat(eventStore.errorOf(graceEvent)).isEmpty();
        assertThat(paymentsWhere(grace, "paypal_sale_id = '" + graceSale + "' AND NOT late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(entries(grace, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(graceSale)).isEmpty();
        assertThat(reload(grace).status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    // ------------------------------------------------------------------ la carrera con el cierre (R6): el cobro legítimo gana

    private static final String JOIN = "/api/tenant/membership/join";
    private static final String ME_CANCEL = "/api/tenant/membership/me/cancel";
    private static final String ME_KEEP = "/api/tenant/membership/me/keep";

    private record Signed(String token, MemberSub sub) { }

    /** Un miembro con la baja pedida que pulsó «mantener»: su sucesora PENDING ya cobró su primera venta. */
    private record Kept(Signed member, MemberSub predecessor, MemberSub successor, String saleId) { }

    /** Alta con sesión sin aprobar (la cuenta ya existía). */
    private Signed signedInPending(String username) {
        api.createUser(admin, username);
        String token = api.login(username, "ClaveUser123");
        return new Signed(token, sub(TenantApi.json(api.post(token, JOIN, "{}"), "$.subscriptionId")));
    }

    /**
     * El cobro legítimo gana la carrera: la venta de la primera cuota se registra y se acredita sobre la fila aún PENDING. La conciliación
     * que sigue a la venta no la activa porque PayPal se sigue leyendo APPROVAL_PENDING, que es justo lo que leyó el camino de cierre
     * antes de tomar el bloqueo de la fila.
     */
    private String chargedWhilePending(MemberSub s) {
        String saleId = newSale();
        assertThat(saleWebhook(newEventId(), s, saleId, Instant.now().toString())).isEqualTo(200);
        assertStillPendingAndCreditedOnce(s, saleId);
        return saleId;
    }

    /** La fila sigue PENDING (sin baja ni periodo) y su única venta, legítima, está acreditada una sola vez y sin reembolso. */
    private void assertStillPendingAndCreditedOnce(MemberSub s, String saleId) {
        MemberSub row = reload(s);
        assertThat(row.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(row.cancellation()).isNull();
        assertThat(row.currentPeriodEnd()).isNull();
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "' AND NOT late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(paymentsWhere(s, "true")).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE_COMMISSION, -150)).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("APPROVAL_PENDING");
    }

    private long accounts(UUID userId, String status) {
        return superuserCount("SELECT count(*) FROM app_user WHERE id = '" + userId + "' AND status = '" + status + "'");
    }

    private long cancelCalls(MemberSub s) { return FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel"); }

    private long allNotices() { return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "'"); }

    /** Miembro (alta con sesión) aprobado que pidió la baja y pulsó «mantener»; la sucesora PENDING ya tiene su venta registrada. */
    private Kept keptWithAChargedSuccessor(String username) {
        Signed m = signedInPending(username);
        FakePayPal.get().activate(m.sub().paypalSubscriptionId());
        MemberSub predecessor = lifecycle.reconcile(m.sub());
        assertThat(predecessor.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(api.post(m.token(), ME_CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), ME_KEEP, "{}")).hasStatusOk();
        MemberSub successor = memberSubs.successorOf(predecessor.id()).orElseThrow();
        assertThat(successor.status()).isEqualTo(SubscriptionStatus.PENDING);
        return new Kept(m, reload(predecessor), successor, chargedWhilePending(successor));
    }

    /**
     * El barrido de 24 h lee APPROVAL_PENDING, pero la primera venta ya está registrada: la fila no se cierra, la cuenta del alta no se
     * borra y la conciliación posterior (PayPal ya aprobó) la activa con esa venta como su primer periodo. Sin duplicar el asiento.
     */
    @Test
    void closeNowDoesNotCloseAPendingRowThatAlreadyHasASale() {
        MemberSub s = pendingPaid("carrera1");   // alta pública: la cuenta PENDING la creó el alta
        String saleId = chargedWhilePending(s);
        ageRow(s.id(), "25 hours");

        List<String> warnings = warnings(reconciler::tick);

        assertStillPendingAndCreditedOnce(s, saleId);
        assertThat(accounts(s.userId(), "PENDING")).isEqualTo(1);   // la cuenta no se borra
        assertThat(cancelCalls(s)).isZero();
        assertThat(notices("membership.welcome")).isZero();
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
        assertThat(warnings).anySatisfy(m -> assertThat(m).contains(s.id().toString()).contains(t.tenantId().toString()));
        for (String m : warnings) {
            assertThat(m).doesNotContain("@").doesNotContain("x.test").doesNotContain("Socio").doesNotContain("15.00").doesNotContain("1500");
        }

        FakePayPal.get().activate(s.paypalSubscriptionId());   // la conciliación del repaso siguiente ve el estado real de PayPal
        reconciler.tick();

        MemberSub active = reload(s);
        assertThat(active.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(active.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(29)));
        assertThat(accounts(s.userId(), "ACTIVE")).isEqualTo(1);
        assertThat(notices("membership.welcome")).isEqualTo(1);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(paymentsWhere(s, "true")).isEqualTo(1);
        assertThat(cancelCalls(s)).isZero();
    }

    /** Regresión: sin ninguna venta registrada, el cierre funciona como siempre (alta pública borra su cuenta; con sesión la deja). */
    @Test
    void closeNowStillClosesAPendingRowWithoutASale() {
        MemberSub publicSignUp = closedBySweep("carrera2a");
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + publicSignUp.userId() + "'")).isZero();
        assertThat(paymentsWhere(publicSignUp, "true")).isZero();
        assertThat(cancelCalls(publicSignUp)).isZero();

        MemberSub signedIn = signedInClosedBySweep("carrera2b");
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + signedIn.userId() + "'")).isEqualTo(1);
        assertThat(paymentsWhere(signedIn, "true")).isZero();
        assertThat(cancelCalls(signedIn)).isZero();
    }

    /** Alta pública que vuelve a unirse con una PENDING de más de 20 h que ya cobró: 409, no se cierra ni se borra la cuenta ni se abre otra alta. */
    @Test
    void aReturningSignUpDoesNotCloseAPendingRowThatAlreadyHasASale() {
        String email = "carrera3@x.test";
        MemberSub s = sub(TenantApi.json(publicJoin(email, null), "$.subscriptionId"));
        String saleId = chargedWhilePending(s);
        ageRow(s.id(), "21 hours");   // pasa de RESUME_MAX_AGE: sin la guarda, el retorno la retiraría y empezaría un alta nueva

        MvcTestResult again = publicJoin(email, null);

        assertThat(again).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEMBERSHIP_EXISTS");
        assertStillPendingAndCreditedOnce(s, saleId);
        assertThat(accounts(s.userId(), "PENDING")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE user_id = '" + s.userId() + "'")).isEqualTo(1);
    }

    /** Alta con sesión que cambia a PagoPlux con una PENDING de PayPal (de 15 min o más) que ya cobró: 409, no se retira ni nace la fila de PagoPlux. */
    @Test
    void switchingToPagoPluxDoesNotCloseAPendingRowThatAlreadyHasASale() {
        PagoPluxTestSettings.configure(settings, rootId);
        try {
            Signed m = signedInPending("carrera4");
            String saleId = chargedWhilePending(m.sub());
            ageRow(m.sub().id(), "16 minutes");

            MvcTestResult switched = api.post(m.token(), JOIN, "{\"provider\":\"PAGOPLUX\"}");

            assertThat(switched).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");
            assertStillPendingAndCreditedOnce(m.sub(), saleId);
            assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE user_id = '" + m.sub().userId() + "'")).isEqualTo(1);
        } finally {
            PagoPluxTestSettings.clear(settings, rootId);
        }
    }

    /** «Mantener» otra vez retira la sucesora PENDING anterior; si ya cobró, no se retira: 409 y sigue siendo la única sucesora. */
    @Test
    void keepingAgainDoesNotCloseAPendingSuccessorThatAlreadyHasASale() {
        Kept k = keptWithAChargedSuccessor("carrera5");

        MvcTestResult again = api.post(k.member().token(), ME_KEEP, "{}");

        assertThat(again).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");
        assertStillPendingAndCreditedOnce(k.successor(), k.saleId());
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE succeeds_id = '" + k.predecessor().id() + "'")).isEqualTo(1);
        assertThat(memberSubs.successorOf(k.predecessor().id()).orElseThrow().id()).isEqualTo(k.successor().id());
        FakePayPal.get().activate(k.successor().paypalSubscriptionId());   // y la conciliación la activa
        assertThat(lifecycle.reconcile(reload(k.successor())).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /** El miembro cancela con una sucesora PENDING que ya cobró: no se retira ni se avisa de nada (409: aún espera la aprobación de PayPal). */
    @Test
    void theMemberCancellingDoesNotCloseAPendingSuccessorThatAlreadyHasASale() {
        Kept k = keptWithAChargedSuccessor("carrera6");
        long notices = allNotices();

        MvcTestResult cancelled = api.post(k.member().token(), ME_CANCEL, "{}");

        assertThat(cancelled).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");
        assertStillPendingAndCreditedOnce(k.successor(), k.saleId());
        assertThat(allNotices()).isEqualTo(notices);
        assertThat(reload(k.predecessor()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /** La institución cancela al miembro con una sucesora PENDING que ya cobró: la sucesora no se retira y no se da por cancelada. */
    @Test
    void theInstitutionCancellingDoesNotCloseAPendingSuccessorThatAlreadyHasASale() {
        Kept k = keptWithAChargedSuccessor("carrera7");

        MvcTestResult cancelled = api.post(admin, "/api/tenant/membership/members/" + k.predecessor().userId() + "/cancel", "{\"refundLastPayment\":false}");

        assertThat(cancelled).hasStatusOk();
        assertStillPendingAndCreditedOnce(k.successor(), k.saleId());
        assertThat(reload(k.predecessor()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /** Se suspende al usuario con una PENDING que ya cobró: no se cierra; cuando PayPal la activa, el repaso corta su cobro como el de cualquier suspendido. */
    @Test
    void suspendingTheUserDoesNotCloseAPendingRowThatAlreadyHasASale() {
        MemberSub s = pendingPaid("carrera8");
        String saleId = chargedWhilePending(s);

        assertThat(api.patch(admin, "/api/tenant/users/" + s.userId(), "{\"status\":\"SUSPENDED\"}")).hasStatusOk();

        assertStillPendingAndCreditedOnce(s, saleId);
        assertThat(accounts(s.userId(), "SUSPENDED")).isEqualTo(1);
        assertThat(notices("membership.cancelled-by-suspension")).isZero();
        FakePayPal.get().activate(s.paypalSubscriptionId());
        assertThat(lifecycle.reconcile(reload(s)).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        lifecycle.sweep();
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.USER_SUSPENDED);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
    }

    /**
     * Lo que prueba: la guarda de {@code closeNow} desde el repaso de una institución suspendida cuando PayPal AÚN lee APPROVAL_PENDING
     * (la lectura va por detrás de la venta, el mismo supuesto de {@link #chargedWhilePending}): la fila no se cierra y, activa, el repaso
     * siguiente le pide la baja de la institución. NO es el orden habitual en producción (una venta implica PayPal ACTIVE): ese es el de
     * {@link #theSuspendedInstitutionSweepOverAChargedPendingRowEndsClosedWithTheSaleCreditedAndNoRefund}.
     */
    @Test
    void theSuspendedInstitutionSweepDoesNotCloseAPendingRowThatAlreadyHasASale() {
        MemberSub s = pendingPaid("carrera9");
        String saleId = chargedWhilePending(s);
        assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/suspend", "{}").getResponse().getStatus()).isEqualTo(200);

        lifecycle.sweep();

        assertStillPendingAndCreditedOnce(s, saleId);
        assertThat(accounts(s.userId(), "PENDING")).isEqualTo(1);
        assertThat(notices("membership.cancelled-by-tenant-suspension")).isZero();
        FakePayPal.get().activate(s.paypalSubscriptionId());
        assertThat(lifecycle.reconcile(reload(s)).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        lifecycle.sweep();
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
    }

    /**
     * El orden REAL de una venta con la institución suspendida (S1): la venta se asentó sobre la PENDING cuando PayPal aún leía
     * APPROVAL_PENDING y la persona aprobó después (PayPal ACTIVE). El repaso de la institución suspendida pide la baja en PayPal (que
     * ahora sí la acepta) y {@code closeNow} no cierra la fila (la venta ya está registrada); mientras la institución siga suspendida cada
     * repaso repite la baja, la lectura y el aviso. La fila acaba cuando llega el aviso de PayPal de que ya está CANCELLED: {@code remoteEnded}
     * la cierra con la venta acreditada, sin periodo y sin reembolso (el mismo final que antes de la guarda), y ahora lo deja en el registro.
     */
    @Test
    void theSuspendedInstitutionSweepOverAChargedPendingRowEndsClosedWithTheSaleCreditedAndNoRefund() {
        MemberSub s = pendingPaid("carrera11");
        String saleId = chargedWhilePending(s);
        FakePayPal.get().activate(s.paypalSubscriptionId());   // la persona aprobó: PayPal ya cobra
        assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/suspend", "{}").getResponse().getStatus()).isEqualTo(200);

        lifecycle.sweep();

        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");   // la baja sí prosperó
        assertThat(FakePayPal.get().cancelReasons(s.paypalSubscriptionId())).contains("Institución suspendida");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PENDING);   // closeNow la rechazó: la venta ya está registrada
        assertThat(accounts(s.userId(), "PENDING")).isEqualTo(1);
        lifecycle.sweep();   // sigue suspendida: el repaso siguiente repite la baja y la lectura, y la fila sigue igual
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PENDING);

        List<String> warnings = warnings(() -> assertThat(webhook("BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}")
                .getResponse().getStatus()).isEqualTo(200));

        assertClosedWithTheSaleCreditedAndNoRefund(s, saleId);
        assertEndedWithASaleWarning(warnings, s);
        assertThat(notices("membership.cancelled-by-tenant-suspension")).isZero();
    }

    /**
     * Cuando PayPal ya informa CANCELLED/EXPIRED no va a activar nunca la fila: ese camino ({@code remoteEnded}) no usa la guarda y sigue
     * cerrándola como hoy; si no, una PENDING con venta se quedaría abierta para siempre y bloquearía una nueva alta. Y como la cierra
     * con la venta acreditada y sin reembolso (límite 5 del ADR 0135), lo dice en el registro con solo ids (I1) y deja la traza de dinero fijada.
     */
    @Test
    void aChargedPendingRowThatPayPalAlreadyEndedIsNotLeftPendingForever() {
        MemberSub s = pendingPaid("carrera10");
        String saleId = chargedWhilePending(s);
        FakePayPal.get().cancel(s.paypalSubscriptionId());

        List<String> warnings = warnings(() -> assertThat(lifecycle.reconcile(reload(s)).status()).isEqualTo(SubscriptionStatus.CANCELLED));

        assertClosedWithTheSaleCreditedAndNoRefund(s, saleId);
        assertEndedWithASaleWarning(warnings, s);
    }

    /**
     * Una PENDING con una venta acreditada que PayPal ya terminó acaba CANCELLED sin periodo ni baja, con la venta acreditada una sola vez
     * (un asiento {@code SALE}, saldo intacto), sin pedir ningún reembolso y con la cuenta que creó el alta ya borrada: un huérfano ya
     * acreditado que solo el aviso y la consulta de {@code docs/deploy.md} §56 sacan a la luz.
     */
    private void assertClosedWithTheSaleCreditedAndNoRefund(MemberSub s, String saleId) {
        MemberSub closed = reload(s);
        assertThat(closed.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(closed.currentPeriodStart()).isNull();
        assertThat(closed.currentPeriodEnd()).isNull();
        assertThat(closed.cancellation()).isNull();
        assertThat(paymentsWhere(s, "true")).isEqualTo(1);
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "' AND NOT late_charge AND status = 'COMPLETED' AND refunded_at IS NULL")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "' AND kind = 'SALE'")).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE, 1500)).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE_COMMISSION, -150)).isEqualTo(1);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1266));
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        assertThat(FakePayPal.get().refundIds(saleId)).isEmpty();
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + s.userId() + "'")).isZero();   // la cuenta del alta se borró
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
    }

    /** Exactamente un aviso de «venta acreditada que PayPal terminó» (id de la membresía y de la institución), y ningún aviso con datos personales ni importes. */
    private void assertEndedWithASaleWarning(List<String> warnings, MemberSub s) {
        assertThat(warnings.stream().filter(m -> m.contains("sin reembolso")).toList()).singleElement()
                .satisfies(m -> assertThat(m).contains(s.id().toString()).contains(t.tenantId().toString()).contains("§56"));
        for (String m : warnings) {
            String withoutIds = m.replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "");
            assertThat(withoutIds).doesNotContain("@").doesNotContain("x.test").doesNotContain("Socio").doesNotContain("15.00").doesNotContain("1500").doesNotContain("0.84");
        }
    }
}
