package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.Quote;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.QuoteRequest;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.CreateIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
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
 * Membresías prepago con PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP, §4.7): cotización con el precio vigente de la oferta y la fila
 * {@code PAGOPLUX} como referencia, activación de una PENDING (cuenta, periodo de un mes, matrícula), extensión de una ACTIVE, venta con
 * tarifa estimada y comisión en el libro mayor, idempotencia por {@code (provider, external_ref)} también con dos llamadas solapadas,
 * conflictos permanentes sin efectos y pagos invisibles para los repasos de PayPal.
 */
class MembershipPagoPluxPurposeTest extends MembershipTestSupport {

    private static final int PRICE = 1500;

    @Autowired MembershipPagoPluxPurpose purpose;
    @Autowired BillingTerms terms;
    @Autowired PaymentStore paymentStore;
    @Autowired IntentService intentService;

    @BeforeEach
    void enablePagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        community();
        offers.upsert(t.tenantId(), true, PRICE, "Club de lectura", null);
    }

    @AfterEach
    void disablePagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    // ------------------------------------------------------------------ utilidades

    private static String tx() { return "TX-M-" + UUID.randomUUID(); }

    private Quote quote(UUID userId, String ref) { return purpose.quote(new QuoteRequest(t.tenantId(), userId, "MEMBERSHIP", ref)); }

    private PaidIntent paid(UUID subId, String transactionId) {
        return new PaidIntent(UUID.randomUUID(), t.tenantId(), null, "MEMBERSHIP", subId.toString(), PRICE, transactionId, "voucher-" + transactionId, Instant.now());
    }

    private UUID fulfill(UUID subId, String transactionId) { return purpose.fulfill(paid(subId, transactionId)); }

    /** Cuenta PENDING como la deja el alta pública. */
    private UUID pendingAccount(String username) {
        UserAccount u = TenantContext.runAs(t.tenantId(), () -> userAccounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es")));
        return u.id();
    }

    /** Alta pública PagoPlux: cuenta PENDING y fila PENDING {@code PAGOPLUX}. */
    private UUID pendingSignUp(String username) { return memberRow(pendingAccount(username), SubscriptionStatus.PENDING, MemberSource.PAGOPLUX, PRICE); }

    private MemberSub sub(UUID id) { return memberSubs.byId(id).orElseThrow(); }

    private long count(String sql) { return superuserCount(sql); }

    private long paymentsOf(String transactionId) {
        return count("SELECT count(*) FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = '" + transactionId + "'");
    }

    private long ledgerOf(UUID paymentId) { return count("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + paymentId + "'"); }

    private long ledgerOfSub(UUID subId) {
        return count("SELECT count(*) FROM ledger_entry l JOIN billing_payment p ON p.id = l.payment_id WHERE p.member_subscription_id = '" + subId + "'");
    }

    private UserAccount.UserStatusView accountStatus(UUID userId) {
        return TenantContext.runAs(t.tenantId(), () -> userAccounts.findById(userId).orElseThrow().status());
    }

    private static Instant plusMonth(Instant i) { return i.atOffset(ZoneOffset.UTC).plus(Period.ofMonths(1)).toInstant(); }

    private static void assertCode(Throwable e, ErrorCode code) {
        assertThat(e).isInstanceOf(DomainException.class);
        assertThat(((DomainException) e).code()).isEqualTo(code);
    }

    private long membershipEnrollments(UUID userId, String status) {
        return count("""
                SELECT count(*) FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                 WHERE m.type = 'MEMBERSHIP' AND e.user_id = '%s' AND e.status = '%s'""".formatted(userId, status));
    }

    // ------------------------------------------------------------------ cotización

    @Test
    void quoteUsesOfferPrice() {
        assertThat(purpose.supports("MEMBERSHIP")).isTrue();
        assertThat(purpose.supports("PLAN")).isFalse();
        UUID pending = pendingSignUp("ppxq1");

        Quote q = quote(null, pending.toString());   // alta pública: sin sesión
        assertThat(q.amountCents()).isEqualTo(PRICE);
        assertThat(q.description()).isEqualTo("Club de lectura");

        // el precio es el VIGENTE de la oferta, no el guardado en la fila; sin título, «Membresía»
        offers.upsert(t.tenantId(), true, 2100, null, null);
        Quote changed = quote(null, pending.toString());
        assertThat(changed.amountCents()).isEqualTo(2100);
        assertThat(changed.description()).isEqualTo("Membresía");

        // renovación con sesión de su ACTIVE PAGOPLUX
        UUID userId = UUID.fromString(api.createUser(admin, "ppxq2"));
        UUID active = memberRow(userId, SubscriptionStatus.ACTIVE, MemberSource.PAGOPLUX, PRICE);
        assertThat(quote(userId, active.toString()).amountCents()).isEqualTo(2100);
        // nadie más puede iniciar el pago de esa ACTIVE: ni sin sesión ni con la de otro
        assertThatThrownBy(() -> quote(null, active.toString())).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> quote(t.adminUserId(), active.toString())).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));

        // una PENDING pública de más de 24 h ya no se cobra sin sesión
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + pending + "'");
        assertThatThrownBy(() -> quote(null, pending.toString())).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));

        // referencia mal formada: 422
        assertThatThrownBy(() -> quote(null, "no-es-uuid")).satisfies(e -> assertCode(e, ErrorCode.VALIDATION));
        assertThatThrownBy(() -> quote(null, null)).satisfies(e -> assertCode(e, ErrorCode.VALIDATION));
    }

    @Test
    void quoteRejectsWhenSellingDisabled() {
        UUID pending = pendingSignUp("ppxq3");
        offers.upsert(t.tenantId(), false, PRICE, "Club", null);
        assertThatThrownBy(() -> quote(null, pending.toString())).satisfies(e -> assertCode(e, ErrorCode.MEMBERSHIP_CLOSED));
        offers.upsert(t.tenantId(), true, 0, "Club", null);   // gratuita: no se cobra con PagoPlux
        assertThatThrownBy(() -> quote(null, pending.toString())).satisfies(e -> assertCode(e, ErrorCode.MEMBERSHIP_CLOSED));
        offers.upsert(t.tenantId(), true, PRICE, "Club", null);   // reabierta: vuelve a cotizar
        assertThat(quote(null, pending.toString()).amountCents()).isEqualTo(PRICE);
    }

    @Test
    void quoteRejectsForeignSubscription() {
        var other = provision("ppxo");
        UUID foreign = UUID.randomUUID();
        Instant now = Instant.now();
        memberSubs.insert(new MemberSub(foreign, other.tenantId(), other.adminUserId(), PRICE, SubscriptionStatus.PENDING, MemberSource.PAGOPLUX, null, null,
                null, null, false, null, now, now));
        assertThatThrownBy(() -> quote(null, foreign.toString())).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> quote(null, UUID.randomUUID().toString())).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));
        // una fila de otra fuente no es una referencia de PagoPlux
        UUID paypal = memberRow(pendingAccount("ppxo2"), SubscriptionStatus.PENDING, MemberSource.PAYPAL, PRICE);
        assertThatThrownBy(() -> quote(null, paypal.toString())).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));

        // y si el pago llega igualmente con la institución equivocada, no se asienta nada
        String tx = tx();
        assertThatThrownBy(() -> fulfill(foreign, tx)).satisfies(e -> assertCode(e, ErrorCode.NOT_FOUND));
        assertThat(paymentsOf(tx)).isZero();
        assertThat(sub(foreign).status()).isEqualTo(SubscriptionStatus.PENDING);
    }

    // ------------------------------------------------------------------ tope por referencia (C6)

    /** Alta pública PagoPlux con un id elegido (con ceros a la izquierda en cada grupo, para poder escribirlo con grupos cortos). */
    private UUID pendingSignUpWithId(String username, UUID id) {
        Instant now = Instant.now();
        memberSubs.insert(new MemberSub(id, t.tenantId(), pendingAccount(username), PRICE, SubscriptionStatus.PENDING, MemberSource.PAGOPLUX, null, null,
                null, null, false, null, now, now));
        return id;
    }

    private static String hex(int n) { return UUID.randomUUID().toString().replace("-", "").substring(0, n); }

    /** Un UUID v4 aleatorio cuyo primer, segundo y último grupo empiezan por ceros. */
    private static UUID zeroPadded() { return UUID.fromString("00" + hex(6) + "-00" + hex(2) + "-4" + hex(3) + "-8" + hex(3) + "-0000" + hex(8)); }

    /** La grafía con grupos cortos (sin ceros a la izquierda) que {@code UUID.fromString} también acepta. */
    private static String shortGroups(UUID id) {
        StringBuilder b = new StringBuilder();
        for (String g : id.toString().split("-")) {
            String s = g.replaceFirst("^0+", "");
            b.append(b.isEmpty() ? "" : "-").append(s.isEmpty() ? "0" : s);
        }
        return b.toString();
    }

    private CreateIntent publicIntent(String ref) { return new CreateIntent(t.tenantId(), null, "MEMBERSHIP", ref, new Payer("1710034065", "Socio", "0991234567", "Calle 1", "socio@x.test")); }

    private long intentsOf(String ref) {
        return count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "' AND purpose = 'MEMBERSHIP' AND purpose_ref = '" + ref + "'");
    }

    @Test
    void spellingsOfOneSubscriptionIdShareThePerReferenceCapAndAreStoredCanonical() {
        UUID id = pendingSignUpWithId("ppxc1", zeroPadded());
        String canonical = id.toString();
        String[] spellings = {canonical.toUpperCase(), canonical, shortGroups(id), "  " + canonical + "  ", shortGroups(id).toUpperCase()};
        assertThat(spellings[2]).isNotEqualTo(canonical).hasSizeLessThan(36);

        for (String s : spellings) intentService.create(publicIntent(s));

        // la 6.ª en la hora, con cualquier grafía, es 429 y no deja fila
        assertThatThrownBy(() -> intentService.create(publicIntent(" " + shortGroups(id) + " "))).satisfies(e -> {
            assertCode(e, ErrorCode.RATE_LIMITED);
            assertThat(((DomainException) e).code().status().value()).isEqualTo(429);
        });
        // todas guardadas con la forma canónica (minúsculas, grupos completos), que es la que la liquidación vuelve a leer
        assertThat(intentsOf(canonical)).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(5);

        // otra alta real de la misma institución sigue pasando: el tope es por referencia
        UUID other = pendingSignUp("ppxc2");
        intentService.create(publicIntent(other.toString().toUpperCase()));
        assertThat(intentsOf(other.toString())).isEqualTo(1);
    }

    @Test
    void anUnparseableSubscriptionIdIsStillA422WithoutAnIntentOrSpendingTheCap() {
        UUID id = pendingSignUp("ppxc3");
        for (int i = 0; i < 4; i++) intentService.create(publicIntent(id.toString()));

        for (String bad : new String[] {"no-es-uuid", id + "-x", "   "}) {
            assertThatThrownBy(() -> intentService.create(publicIntent(bad))).satisfies(e -> assertCode(e, ErrorCode.VALIDATION));
        }
        assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(4);
        intentService.create(publicIntent(id.toString()));   // el 5.º aún cabe
        assertThat(intentsOf(id.toString())).isEqualTo(5);
    }

    // ------------------------------------------------------------------ liquidación

    @Test
    void activatePendingMakesMemberActiveWithOneMonth() {
        UUID id = pendingSignUp("ppxa1");
        MemberSub before = sub(id);
        assertThat(accountStatus(before.userId())).isEqualTo(UserAccount.UserStatusView.PENDING);
        PaidIntent p = paid(id, tx());

        UUID paymentId = purpose.fulfill(p);

        assertThat(paymentId).isNotNull();
        MemberSub s = sub(id);
        assertThat(s.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(s.source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(s.currentPeriodStart()).isCloseTo(p.paidAt(), within(10, ChronoUnit.SECONDS));
        assertThat(s.currentPeriodEnd()).isEqualTo(plusMonth(s.currentPeriodStart()));
        assertThat(accountStatus(s.userId())).isEqualTo(UserAccount.UserStatusView.ACTIVE);
        assertThat(lifecycle.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices(MembershipNotificationTypes.WELCOME)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.MEMBER_JOINED)).isPositive();
    }

    @Test
    void activateWritesLedgerSaleFeeAndCommission() {
        UUID id = pendingSignUp("ppxl1");
        String tx = tx();
        UUID paymentId = fulfill(id, tx);

        SaleCharges expected = SaleCharges.of(PRICE, null, terms.estimateFeeCents("PAGOPLUX", PRICE), terms.commissionPct(t.tenantId()));
        assertThat(expected.feeCents()).isEqualTo(90);   // 4 % de 1500 = 60, más 30
        assertThat(expected.commissionCents()).isPositive();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE id = '" + paymentId + "' AND provider = 'PAGOPLUX' AND external_ref = '" + tx
                + "' AND paypal_sale_id IS NULL AND kind = 'MEMBERSHIP' AND status = 'COMPLETED' AND NOT late_charge AND amount_cents = " + PRICE
                + " AND member_subscription_id = '" + id + "' AND tenant_id = '" + t.tenantId() + "' AND fee_cents = " + expected.feeCents()
                + " AND fee_estimated AND commission_pct = " + expected.commissionPct() + " AND commission_cents = " + expected.commissionCents())).isEqualTo(1);

        assertThat(ledgerOf(paymentId)).isEqualTo(3);
        String entries = "SELECT count(*) FROM ledger_entry WHERE payment_id = '" + paymentId + "' AND tenant_id = '" + t.tenantId() + "' AND ";
        assertThat(count(entries + "kind = 'SALE' AND amount_cents = " + PRICE)).isEqualTo(1);
        assertThat(count(entries + "kind = 'PROCESSOR_FEE' AND amount_cents = " + (-expected.feeCents()))).isEqualTo(1);
        assertThat(count(entries + "kind = 'SALE_COMMISSION' AND amount_cents = " + (-expected.commissionCents()))).isEqualTo(1);

        // aparece en los cobros de la institución con sus cargos
        var payments = api.get(admin, "/api/tenant/membership/payments");
        assertThat(TenantApi.<String>json(payments, "$.content[0].id")).isEqualTo(paymentId.toString());
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].feeCents")).isEqualTo(expected.feeCents());
    }

    @Test
    void activateTriggersMembershipChanged() {
        String courseId = course("PPX-C1", true);
        UUID userId = UUID.fromString(api.createUser(admin, "ppxe1"));   // alta con sesión: la cuenta ya existe
        UUID id = memberRow(userId, SubscriptionStatus.PENDING, MemberSource.PAGOPLUX, PRICE);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isZero();

        fulfill(id, tx());

        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        String token = api.login("ppxe1", "ClaveUser123");
        List<String> mine = TenantApi.json(api.get(token, "/api/tenant/me/courses"), "$[*].course.id");
        assertThat(mine).containsExactly(courseId);
    }

    @Test
    void secondPaymentExtendsActiveRow() {
        UUID id = pendingSignUp("ppxr1");
        fulfill(id, tx());
        MemberSub first = sub(id);
        superuser("UPDATE member_subscription SET expiring_notified_at = now() WHERE id = '" + id + "'");
        assertThat(sub(id).expiringNotifiedAt()).isNotNull();

        UUID second = fulfill(id, tx());

        MemberSub after = sub(id);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodStart()).isEqualTo(first.currentPeriodStart());
        assertThat(after.currentPeriodEnd()).isEqualTo(plusMonth(first.currentPeriodEnd()));
        assertThat(after.expiringNotifiedAt()).isNull();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + id + "' AND provider = 'PAGOPLUX'")).isEqualTo(2);
        assertThat(ledgerOf(second)).isEqualTo(3);
        assertThat(notices(MembershipNotificationTypes.WELCOME)).isEqualTo(1);   // la renovación no repite la bienvenida

        // vencida pero aún sin barrer: el mes nuevo cuenta desde ahora, no desde el fin pasado
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '3 days' WHERE id = '" + id + "'");
        Instant now = Instant.now();
        fulfill(id, tx());
        MemberSub lapsed = sub(id);
        assertThat(lapsed.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(lapsed.currentPeriodStart()).isCloseTo(now, within(10, ChronoUnit.SECONDS));
        assertThat(lapsed.currentPeriodEnd()).isCloseTo(plusMonth(now), within(10, ChronoUnit.SECONDS));
    }

    @Test
    void fulfillIsIdempotentByTransactionId() {
        UUID id = pendingSignUp("ppxi1");
        PaidIntent p = paid(id, tx());
        UUID first = purpose.fulfill(p);
        MemberSub s = sub(id);

        UUID again = purpose.fulfill(p);

        assertThat(again).isEqualTo(first);
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(ledgerOfSub(id)).isEqualTo(3);
        assertThat(sub(id).currentPeriodEnd()).isEqualTo(s.currentPeriodEnd());
        assertThat(notices(MembershipNotificationTypes.WELCOME)).isEqualTo(1);

        // la fila cambió después (vencida): el reintento del mismo pago devuelve su id, sin conflicto ni efectos
        superuser("UPDATE member_subscription SET status = 'EXPIRED' WHERE id = '" + id + "'");
        assertThat(purpose.fulfill(p)).isEqualTo(first);
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    /**
     * Dos {@code fulfill} solapados del mismo {@code transactionId} (el reintento de la liquidación con el primero aún en curso): se
     * retiene el bloqueo de la fila desde otra conexión hasta que ambos esperan en él, y se suelta. Un solo pago, un solo juego de
     * asientos, un solo cambio de periodo y el mismo id devuelto.
     */
    @Test
    void overlappingFulfillsForTheSameTransactionApplyOnce() throws Exception {
        UUID id = pendingSignUp("ppxc1");
        fulfill(id, tx());
        MemberSub before = sub(id);
        PaidIntent p = paid(id, tx());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = superuserConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_xact_lock(hashtextextended('membership:sub:' || '" + id + "', 0))");
            }
            Callable<UUID> call = () -> purpose.fulfill(p);
            Future<UUID> a = pool.submit(call);
            Future<UUID> b = pool.submit(call);
            awaitAdvisoryWaiters(holder, 2);
            holder.commit();   // suelta el bloqueo: los dos compiten de verdad
            UUID ida = a.get(30, TimeUnit.SECONDS);
            UUID idb = b.get(30, TimeUnit.SECONDS);
            assertThat(ida).isEqualTo(idb).isNotNull();
            assertThat(ledgerOf(ida)).isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(ledgerOfSub(id)).isEqualTo(6);   // dos pagos distintos, tres asientos cada uno
        assertThat(sub(id).currentPeriodEnd()).isEqualTo(plusMonth(before.currentPeriodEnd()));   // una sola extensión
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
        throw new AssertionError("Los dos fulfill no llegaron a esperar el bloqueo de la fila");
    }

    @Test
    void permanentConflictsLeaveNoEffects() {
        // cerrada (CANCELLED o EXPIRED): no se reactiva
        for (SubscriptionStatus closed : List.of(SubscriptionStatus.CANCELLED, SubscriptionStatus.EXPIRED)) {
            UUID id = memberRow(UUID.fromString(api.createUser(admin, "ppxk" + closed.name().toLowerCase())), closed, MemberSource.PAGOPLUX, PRICE);
            String tx = tx();
            assertThatThrownBy(() -> fulfill(id, tx)).satisfies(e -> assertCode(e, ErrorCode.BILLING_STATE));
            assertThat(paymentsOf(tx)).isZero();
            assertThat(sub(id).status()).isEqualTo(closed);
        }
        // de otra fuente
        UUID paypal = memberRow(pendingAccount("ppxk2"), SubscriptionStatus.PENDING, MemberSource.PAYPAL, PRICE);
        String tx2 = tx();
        assertThatThrownBy(() -> fulfill(paypal, tx2)).satisfies(e -> assertCode(e, ErrorCode.BILLING_STATE));
        assertThat(paymentsOf(tx2)).isZero();
        assertThat(sub(paypal).status()).isEqualTo(SubscriptionStatus.PENDING);
        // PENDING cuya cuenta ya no existe
        UUID gone = pendingSignUp("ppxk3");
        UUID goneUser = sub(gone).userId();
        assertThat(TenantContext.runAs(t.tenantId(), () -> userAccounts.deleteIfPending(goneUser))).isTrue();
        String tx3 = tx();
        assertThatThrownBy(() -> fulfill(gone, tx3)).satisfies(e -> assertCode(e, ErrorCode.BILLING_STATE));
        assertThat(paymentsOf(tx3)).isZero();
        assertThat(sub(gone).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(ledgerOfSub(gone)).isZero();
        // referencia mal formada
        PaidIntent bad = new PaidIntent(UUID.randomUUID(), t.tenantId(), null, "MEMBERSHIP", "x", PRICE, tx(), "v", Instant.now());
        assertThatThrownBy(() -> purpose.fulfill(bad)).satisfies(e -> assertCode(e, ErrorCode.VALIDATION));
    }

    @Test
    void pagoPluxPaymentIsIgnoredByPayPalJobs() {
        UUID id = pendingSignUp("ppxj1");
        UUID paymentId = fulfill(id, tx());
        assertThat(paymentStore.membershipSalesToVerify(Instant.now().minus(1, ChronoUnit.DAYS), 100_000))
                .extracting(PaymentStore.Payment::id).doesNotContain(paymentId);
        assertThat(paymentStore.lateChargesToRefund(100_000)).extracting(PaymentStore.LateCharge::paymentId).doesNotContain(paymentId);
    }
}
