package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalTransitionsTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;

    private Withdrawal request(TestFixtures.ProvisionedTenant tenant, long cents) {
        return service.request(tenant.tenantId(), tenant.adminUserId(), cents, currentPct(), WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    private Withdrawal request(long cents) { return request(t, cents); }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    private static <R> List<R> race(int n, Callable<R> call) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<R>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) fs.add(pool.submit(() -> { go.await(); return call.call(); }));
            go.countDown();
            List<R> out = new ArrayList<>();
            for (Future<R> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    /** «changed», «noop» o el código del error de dominio: el resultado de una llamada concurrente sin perder la excepción. */
    private static String outcome(Callable<WithdrawalService.Result> call) throws Exception {
        try {
            return call.call().changed() ? "changed" : "noop";
        } catch (DomainException e) {
            return e.code().name();
        }
    }

    private Connection superuserConnection() throws Exception {
        return DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"));
    }

    private void awaitWaiters(String condition, int n, List<? extends Future<?>> pending) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (superuserCount("SELECT count(*) FROM pg_stat_activity WHERE " + condition) < n) {
            assertThat(System.nanoTime()).as("las llamadas esperan el bloqueo").isLessThan(deadline);
            assertThat(pending).as("ninguna llamada termina sin el bloqueo").noneMatch(Future::isDone);
            Thread.onSpinWait();
        }
    }

    @Test
    void approveThenPaidKeepsTheReservationAndRepeatsAreNoOps() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        assertThat(service.approve(w.id(), rootId).changed()).isTrue();
        assertThat(service.approve(w.id(), rootId).changed()).isFalse();
        WithdrawalService.Result paid = service.markPaid(w.id(), rootId, " PP-123 ");
        assertThat(paid.changed()).isTrue();
        assertThat(paid.withdrawal().status()).isEqualTo(WithdrawalStatus.PAID);
        assertThat(paid.withdrawal().paidReference()).isEqualTo("PP-123");
        assertThat(ledgerSum(t.tenantId())).isZero();               // pagar no mueve el saldo: ya estaba reservado (R5)
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isZero();
        assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED", "APPROVED", "PAID");
    }

    @Test
    void paidIsIdempotentWithTheSameReferenceAndConflictsOtherwise() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        service.approve(w.id(), rootId);
        assertThat(service.markPaid(w.id(), rootId, "PP-123").changed()).isTrue();
        assertThat(service.markPaid(w.id(), rootId, "PP-123").changed()).isFalse();
        assertCode(() -> service.markPaid(w.id(), rootId, "PP-999"), ErrorCode.WITHDRAWAL_STATE);
        assertCode(() -> service.markPaid(w.id(), rootId, "   "), ErrorCode.VALIDATION);
        assertThat(withdrawals.byId(w.id()).orElseThrow().paidReference()).isEqualTo("PP-123");
        assertThat(withdrawals.events(w.id())).filteredOn(e -> e.action().equals("PAID")).hasSize(1);
    }

    @Test
    void paidReferenceIsUniqueAcrossWithdrawals() {
        TestFixtures.ProvisionedTenant other = provision("wdr");
        credit(t.tenantId(), 10_000);
        credit(other.tenantId(), 10_000);
        Withdrawal a = request(t, 5_000);
        Withdrawal b = request(other, 5_000);
        service.approve(a.id(), rootId);
        service.approve(b.id(), rootId);
        service.markPaid(a.id(), rootId, "PP-SAME");
        assertThatThrownBy(() -> service.markPaid(b.id(), rootId, "PP-SAME")).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT);
            assertThat(e.messageKey()).isEqualTo("error.withdrawal.reference-taken");
        });
        assertThat(withdrawals.byId(b.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.APPROVED);
    }

    /** F4: la referencia se normaliza (recortada y en mayúsculas): «abc-123» después de «ABC-123» es la misma referencia. */
    @Test
    void paidReferencesAreTrimmedUppercasedAndComparedCaseInsensitively() {
        TestFixtures.ProvisionedTenant other = provision("wdu");
        credit(t.tenantId(), 10_000);
        credit(other.tenantId(), 10_000);
        Withdrawal a = request(t, 5_000);
        Withdrawal b = request(other, 5_000);
        service.approve(a.id(), rootId);
        service.approve(b.id(), rootId);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        WithdrawalService.Result paid = service.markPaid(a.id(), rootId, "  abc-" + suffix + "  ");
        assertThat(paid.withdrawal().paidReference()).isEqualTo("ABC-" + suffix.toUpperCase(java.util.Locale.ROOT));
        assertThat(service.markPaid(a.id(), rootId, "Abc-" + suffix).changed()).isFalse();   // misma referencia: no-op
        assertThatThrownBy(() -> service.markPaid(b.id(), rootId, "ABC-" + suffix.toUpperCase(java.util.Locale.ROOT)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.messageKey()).isEqualTo("error.withdrawal.reference-taken"));
        assertThatThrownBy(() -> service.markPaid(b.id(), rootId, "abc-" + suffix))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.messageKey()).isEqualTo("error.withdrawal.reference-taken"));
        assertThat(withdrawals.byId(b.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.APPROVED);
    }

    /**
     * F8: dos instituciones no comparten bloqueo, así que la consulta previa de la referencia no basta. Otra conexión deja sin confirmar
     * el pago del retiro de la otra institución con la referencia; markPaid no la ve, su UPDATE espera al único y, al confirmarse la otra,
     * el único salta: debe responder 409 reference-taken (no un 500) y dejar el retiro APPROVED, sin evento PAID.
     */
    @Test
    void paidReferenceRaceAcrossTenantsIsAConflictNotAServerError() throws Exception {
        TestFixtures.ProvisionedTenant other = provision("wdk");
        credit(t.tenantId(), 10_000);
        credit(other.tenantId(), 10_000);
        Withdrawal a = request(t, 5_000);
        Withdrawal b = request(other, 5_000);
        service.approve(a.id(), rootId);
        service.approve(b.id(), rootId);
        String ref = ("PP-RACE-" + UUID.randomUUID()).toUpperCase(java.util.Locale.ROOT);   // como la guarda markPaid (F4)
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection holder = superuserConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("UPDATE withdrawal SET status = 'PAID', paid_by = '" + rootId + "', paid_at = now(), paid_reference = '" + ref
                        + "', updated_at = now() WHERE id = '" + b.id() + "'");
            }
            Future<WithdrawalService.Result> pending = pool.submit(() -> service.markPaid(a.id(), rootId, ref));
            awaitWaiters("wait_event_type = 'Lock' AND wait_event = 'transactionid' AND query ILIKE '%UPDATE withdrawal SET status = ''PAID''%'", 1,
                    List.of(pending));
            holder.commit();
            assertThatThrownBy(() -> pending.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .cause().isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT);
                        assertThat(e.messageKey()).isEqualTo("error.withdrawal.reference-taken");
                    });
        } finally {
            pool.shutdownNow();
        }
        Withdrawal after = withdrawals.byId(a.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(WithdrawalStatus.APPROVED);
        assertThat(after.paidReference()).isNull();
        assertThat(withdrawals.events(a.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED", "APPROVED");
        assertThat(service.markPaid(a.id(), rootId, ref + "-B").changed()).isTrue();   // la transacción revertida no deja nada a medias
    }

    @Test
    void concurrentPaidCallsRecordOnePaidEvent() throws Exception {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        service.approve(w.id(), rootId);
        List<WithdrawalService.Result> results = race(4, () -> service.markPaid(w.id(), rootId, "PP-RACE"));
        assertThat(results).filteredOn(WithdrawalService.Result::changed).hasSize(1);
        assertThat(withdrawals.events(w.id())).filteredOn(e -> e.action().equals("PAID")).hasSize(1);
    }

    @Test
    void rejectFromRequestedOrApprovedReturnsTheMoneyOnce() {
        credit(t.tenantId(), 10_000);
        Withdrawal a = request(4_000);
        WithdrawalService.Result r = service.reject(a.id(), rootId, "  Correo de PayPal incorrecto  ");
        assertThat(r.withdrawal().rejectReason()).isEqualTo("Correo de PayPal incorrecto");
        assertThat(service.reject(a.id(), rootId, "otra vez").changed()).isFalse();
        assertThat(ledgerCount(a.id(), "ADJUSTMENT")).isEqualTo(1);
        Withdrawal b = request(10_000);
        service.approve(b.id(), rootId);
        service.reject(b.id(), rootId, "La transferencia rebotó");   // «fallo de pago» desde APPROVED
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        Withdrawal c = request(10_000);
        assertCode(() -> service.reject(c.id(), rootId, " "), ErrorCode.VALIDATION);
    }

    @Test
    void concurrentRejectsReturnTheMoneyOnce() throws Exception {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        List<WithdrawalService.Result> results = race(4, () -> service.reject(w.id(), rootId, "duplicado"));
        assertThat(results).filteredOn(WithdrawalService.Result::changed).hasSize(1);
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isEqualTo(1);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
    }

    /**
     * La cancelación de la institución y la aprobación del portal toman el mismo bloqueo y releen bajo él: nunca terminan las dos bien.
     * Primera ronda determinista (otra conexión retiene el bloqueo hasta que ambas esperan); luego carreras libres. En cada ronda el
     * resultado es coherente con el libro mayor: CANCELLED ⇒ un ADJUSTMENT y el saldo devuelto; APPROVED ⇒ sin ADJUSTMENT y reservado.
     */
    @Test
    void cancelAndApproveRacingNeverBothSucceed() throws Exception {
        credit(t.tenantId(), 10_000);
        for (int round = 0; round < 4; round++) {
            Withdrawal w = request(10_000);
            Callable<String> approve = () -> outcome(() -> service.approve(w.id(), rootId));
            Callable<String> cancel = () -> outcome(() -> service.cancel(t.tenantId(), t.adminUserId(), w.id()));
            List<String> outcomes;
            if (round == 0) {
                ExecutorService pool = Executors.newFixedThreadPool(2);
                try (Connection holder = superuserConnection()) {
                    holder.setAutoCommit(false);
                    try (Statement st = holder.createStatement()) {
                        st.execute("SELECT pg_advisory_xact_lock(hashtextextended('withdrawal:tenant:' || '" + t.tenantId() + "', 0))");
                    }
                    List<Future<String>> pending = List.of(pool.submit(approve), pool.submit(cancel));
                    awaitWaiters("wait_event_type = 'Lock' AND wait_event = 'advisory' AND query ILIKE '%withdrawal:tenant:%' AND pid <> pg_backend_pid()",
                            2, pending);
                    holder.commit();
                    outcomes = List.of(pending.get(0).get(30, TimeUnit.SECONDS), pending.get(1).get(30, TimeUnit.SECONDS));
                } finally {
                    pool.shutdownNow();
                }
            } else {
                outcomes = raceTwo(approve, cancel);
            }
            assertThat(outcomes).as("ronda %d", round).containsOnlyOnce("changed").contains("WITHDRAWAL_STATE");
            Withdrawal after = withdrawals.byId(w.id()).orElseThrow();
            if (after.status() == WithdrawalStatus.CANCELLED) {
                assertThat(outcomes.get(1)).isEqualTo("changed");
                assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isEqualTo(1);
                assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
                assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED", "CANCELLED");
            } else {
                assertThat(after.status()).isEqualTo(WithdrawalStatus.APPROVED);
                assertThat(outcomes.get(0)).isEqualTo("changed");
                assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isZero();
                assertThat(ledgerSum(t.tenantId())).isZero();
                assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED", "APPROVED");
                service.reject(w.id(), rootId, "libera la ronda");   // devuelve el bruto para la siguiente ronda
            }
        }
    }

    /** Lanza aprobar y cancelar a la vez; devuelve [aprobar, cancelar]. */
    private static List<String> raceTwo(Callable<String> approve, Callable<String> cancel) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> a = pool.submit(() -> { go.await(); return approve.call(); });
            Future<String> c = pool.submit(() -> { go.await(); return cancel.call(); });
            go.countDown();
            return List.of(a.get(60, TimeUnit.SECONDS), c.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void invalidTransitionsAreConflicts() {
        credit(t.tenantId(), 20_000);
        Withdrawal w = request(5_000);
        assertCode(() -> service.markPaid(w.id(), rootId, "PP-1"), ErrorCode.WITHDRAWAL_STATE);                  // REQUESTED → PAID (R16)
        service.approve(w.id(), rootId);
        assertCode(() -> service.cancel(t.tenantId(), t.adminUserId(), w.id()), ErrorCode.WITHDRAWAL_STATE);      // la institución no cancela una aprobada
        service.markPaid(w.id(), rootId, "PP-1");
        assertCode(() -> service.reject(w.id(), rootId, "tarde"), ErrorCode.WITHDRAWAL_STATE);
        assertCode(() -> service.approve(w.id(), rootId), ErrorCode.WITHDRAWAL_STATE);
        Withdrawal c = request(5_000);
        service.cancel(t.tenantId(), t.adminUserId(), c.id());
        assertCode(() -> service.approve(c.id(), rootId), ErrorCode.WITHDRAWAL_STATE);
        assertCode(() -> service.approve(UUID.randomUUID(), rootId), ErrorCode.NOT_FOUND);
    }

    /** Retirar no cobra comisión: ni un ajuste antiguo guardado la reactiva, ni cambia los asientos al aprobar o pagar. */
    @Test
    void storedCommissionSettingIsIgnoredByWithdrawals() {
        setCommission(25);
        credit(t.tenantId(), 20_000);
        assertThat(service.summary(t.tenantId()).commissionPct()).isZero();
        Withdrawal a = request(10_000);
        List<WithdrawalLedgerStore.Entry> reserved = withdrawalLedger.ofWithdrawal(a.id());
        assertThat(reserved).extracting(WithdrawalLedgerStore.Entry::kind, WithdrawalLedgerStore.Entry::amountCents)
                .containsExactly(tuple("WITHDRAWAL", -10_000L));
        service.approve(a.id(), rootId);
        Withdrawal paid = service.markPaid(a.id(), rootId, "PP-C1").withdrawal();
        assertThat(paid.commissionPct()).isEqualByComparingTo("0");
        assertThat(paid.commissionCents()).isZero();
        assertThat(paid.netCents()).isEqualTo(10_000);
        assertThat(withdrawalLedger.ofWithdrawal(a.id())).containsExactlyElementsOf(reserved);   // mismos asientos, ninguno nuevo
        Withdrawal b = request(10_000);
        service.reject(b.id(), rootId, "prueba");
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);   // se devuelve exactamente el bruto
    }

    /**
     * Retiro heredado (solicitado antes de ADR-0104) con comisión: su fila y sus asientos WITHDRAWAL (neto) y COMMISSION, como los
     * escribía la reserva anterior. Rechazarlo devuelve el bruto completo y el saldo vuelve al de antes de solicitarlo.
     */
    @Test
    void rejectingALegacyWithdrawalWithCommissionReturnsTheFullGross() {
        credit(t.tenantId(), 10_000);
        long before = tenantBalance.of(t.tenantId()).availableCents();
        UUID id = UUID.randomUUID();
        jdbc().sql("""
                INSERT INTO withdrawal (id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method,
                                        destination_enc, destination_hint)
                VALUES (:id, :t, :by, 'REQUESTED', 10000, 10, 1000, 9000, 'PAYPAL', :enc, 'pa***@x.test')""")
                .param("id", id).param("t", t.tenantId()).param("by", t.adminUserId()).param("enc", new byte[] {1}).update();
        for (Object[] e : List.<Object[]>of(new Object[] {"WITHDRAWAL", -9_000L, "retiro " + id}, new Object[] {"COMMISSION", -1_000L, "comisión 10 % del retiro " + id})) {
            jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, withdrawal_id, note) VALUES (:id, :t, :k, :a, :at, :w, :n)")
                    .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("k", e[0]).param("a", e[1])
                    .param("at", WithdrawalLedgerStore.DEBIT_AVAILABLE_AT).param("w", id).param("n", e[2]).update();
        }
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(before - 10_000);

        assertThat(service.reject(id, rootId, "retiro heredado").changed()).isTrue();

        assertThat(withdrawalLedger.ofWithdrawal(id)).extracting(WithdrawalLedgerStore.Entry::kind, WithdrawalLedgerStore.Entry::amountCents)
                .containsExactlyInAnyOrder(tuple("WITHDRAWAL", -9_000L), tuple("COMMISSION", -1_000L), tuple("ADJUSTMENT", 10_000L));
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(before);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
    }

    private void refund(long cents) {
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, note) VALUES (:id, :t, 'REFUND', :a, now() - interval '1 minute', 'reembolso de prueba')")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("a", -cents).update();
    }

    @Test
    void approveIsRefusedWhileTheAvailableBalanceIsNegative() {
        credit(t.tenantId(), 5_000);
        Withdrawal w = request(5_000);
        refund(600);
        assertThatThrownBy(() -> service.approve(w.id(), rootId)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_BALANCE_NEGATIVE);
            assertThat(e.properties()).containsEntry("availableCents", -600L);
        });
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        service.reject(w.id(), rootId, "saldo negativo");
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(4_400);
    }

    @Test
    void markPaidIsNeverBlockedByTheBalance() {
        credit(t.tenantId(), 5_000);
        Withdrawal w = request(5_000);
        service.approve(w.id(), rootId);
        refund(600);
        assertThat(service.markPaid(w.id(), rootId, "PP-NEG").withdrawal().status()).isEqualTo(WithdrawalStatus.PAID);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(-600);
    }

    @Test
    void negativeBalanceAfterARefundBlocksTheNextRequest() {
        setMin(100);
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        service.approve(w.id(), rootId);
        service.markPaid(w.id(), rootId, "PP-N1");
        credit(t.tenantId(), -3_000);   // reembolso posterior al retiro (en B, un REFUND ligado a su pago)
        assertThat(service.summary(t.tenantId()).availableCents()).isEqualTo(-3_000);
        assertThatThrownBy(() -> request(2_000)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_INSUFFICIENT);
            assertThat(e.properties()).containsEntry("availableCents", -3_000L);
        });
    }
}
