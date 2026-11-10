package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

class WithdrawalRequestTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;
    @Autowired SecretBox box;
    @Autowired Destinations destinations;
    @Autowired WithdrawalNotifier notifier;
    @Autowired PlatformTransactionManager txManager;

    private Withdrawal request(long cents) {
        return service.request(t.tenantId(), t.adminUserId(), cents, currentPct(), WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void newRequestHasNoCommission() {
        credit(t.tenantId(), 5_000);
        Withdrawal w = request(5_000);
        assertThat(w.commissionCents()).isZero();
        assertThat(w.commissionPct()).isEqualByComparingTo("0");
        assertThat(w.netCents()).isEqualTo(5_000);
        assertThat(withdrawalLedger.ofWithdrawal(w.id())).extracting(WithdrawalLedgerStore.Entry::kind, WithdrawalLedgerStore.Entry::amountCents)
                .containsExactly(tuple("WITHDRAWAL", -5_000L));
    }

    @Test
    void requestReservesTheGross() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        assertThat(w.status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(w.grossCents()).isEqualTo(10_000);
        assertThat(w.commissionCents()).isZero();
        assertThat(w.netCents()).isEqualTo(10_000);
        assertThat(w.commissionPct()).isEqualByComparingTo("0");
        assertThat(w.destinationHint()).isEqualTo("pa***@instituto.test");
        assertThat(ledgerSum(t.tenantId())).isZero();
        WithdrawalService.Summary s = service.summary(t.tenantId());
        assertThat(s.availableCents()).isZero();
        assertThat(s.open().id()).isEqualTo(w.id());
        assertThat(s.processingHours()).isEqualTo(24);
        assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action, WithdrawalStore.Event::actorKind)
                .containsExactly(tuple("REQUESTED", "TENANT_USER"));
    }

    @Test
    void belowTheMinimumAboveTheAvailableAndPendingMoneyAreRejected() {
        credit(t.tenantId(), 5_000);
        credit(t.tenantId(), 5_000, Instant.now().plusSeconds(86_400L * 7));   // retenido (billing.hold_days de B)
        assertThatThrownBy(() -> request(1_999)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_BELOW_MIN);
            assertThat(e.properties()).containsEntry("minCents", 2_000L);
        });
        assertThatThrownBy(() -> request(6_000)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_INSUFFICIENT);
            assertThat(e.properties()).containsEntry("availableCents", 5_000L);
        });
        WithdrawalService.Summary s = service.summary(t.tenantId());
        assertThat(s.availableCents()).isEqualTo(5_000);
        assertThat(s.pendingCents()).isEqualTo(5_000);
        assertThat(request(5_000).status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).hasSize(1);   // los rechazos no dejaron filas
    }

    /** F3: la comisión confirmada por la institución tiene que ser la vigente; si no, 409 tipado y nada escrito. */
    @Test
    void aStaleExpectedCommissionIsRejectedBeforeReservingAnything() {
        credit(t.tenantId(), 10_000);
        setCommission(12);   // un ajuste antiguo guardado: los retiros ya no lo leen
        assertThatThrownBy(() -> service.request(t.tenantId(), t.adminUserId(), 5_000, BigDecimal.TEN, WithdrawalMethod.PAYPAL,
                DestinationsTest.paypal("pagos@instituto.test"))).isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_TERMS_CHANGED);
                    assertThat(e.properties()).containsEntry("commissionPct", 0).containsEntry("minCents", 2_000L);
                });
        assertCode(() -> service.request(t.tenantId(), t.adminUserId(), 5_000, null, WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test")),
                ErrorCode.WITHDRAWAL_TERMS_CHANGED);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).isEmpty();
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 5_000, new BigDecimal("0.00"), WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
        assertThat(w.commissionPct()).isEqualByComparingTo("0");
        assertThat(w.commissionCents()).isZero();
    }

    @Test
    void onlyOneOpenRequestPerTenant() {
        credit(t.tenantId(), 10_000);
        request(3_000);
        assertCode(() -> request(3_000), ErrorCode.WITHDRAWAL_OPEN);
    }

    @Test
    void concurrentRequestsNeverExceedTheBalance() throws Exception {
        credit(t.tenantId(), 10_000);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    try {
                        request(6_000);
                        created.incrementAndGet();
                    } catch (DomainException e) {
                        refused.incrementAndGet();   // WITHDRAWAL_OPEN o WITHDRAWAL_INSUFFICIENT; cualquier otra excepción hace fallar f.get
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(created.get()).isEqualTo(1);
        assertThat(refused.get()).isEqualTo(3);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(4_000);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(4_000);
    }

    /**
     * E9 (F6), parte secuencial: sin ninguna solicitud abierta, la comprobación del saldo es la que decide y lee el libro mayor vivo.
     * Más que lo disponible → INSUFFICIENT; exactamente lo disponible → se reserva; un asiento negativo posterior (reembolso de B) no
     * deshace la reserva, y la siguiente solicitud ve el saldo que dejó.
     */
    @Test
    void theBalanceCheckDecidesAgainstTheLiveLedgerWhenNoRequestIsOpen() {
        credit(t.tenantId(), 10_000);
        assertThatThrownBy(() -> request(10_001)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_INSUFFICIENT);
            assertThat(e.properties()).containsEntry("availableCents", 10_000L);
        });
        assertThat(withdrawals.openOf(t.tenantId())).isEmpty();
        Withdrawal w = request(10_000);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isZero();

        credit(t.tenantId(), -3_000);   // p. ej. un reembolso confirmado después de solicitar
        assertThat(ledgerCount(w.id(), "WITHDRAWAL")).isEqualTo(1);
        assertThat(ledgerCount(w.id(), "COMMISSION")).isZero();
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(-3_000);

        service.cancel(t.tenantId(), t.adminUserId(), w.id());
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(7_000);
        assertThatThrownBy(() -> request(7_001)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_INSUFFICIENT);
            assertThat(e.properties()).containsEntry("availableCents", 7_000L);
        });
        assertThat(request(7_000).grossCents()).isEqualTo(7_000);
    }

    /**
     * E9 (F6), el «bajo el bloqueo»: otra conexión toma el bloqueo de la institución y, dentro de esa transacción aún sin confirmar,
     * acredita el saldo. La solicitud espera el bloqueo y, al confirmarse la otra, lee el saldo nuevo y reserva. Si leyera el saldo antes
     * de obtener el bloqueo, vería 0 y respondería INSUFFICIENT.
     */
    @Test
    void theBalanceIsReadOnlyAfterTheTenantLockIsHeld() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection holder = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"))) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_xact_lock(hashtextextended('withdrawal:tenant:' || '" + t.tenantId() + "', 0))");
                st.execute("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, note) VALUES ('" + UUID.randomUUID() + "', '"
                        + t.tenantId() + "', 'ADJUSTMENT', 5000, now() - interval '1 minute', 'saldo de prueba')");
            }
            Future<Withdrawal> pending = pool.submit(() -> request(5_000));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (superuserCount("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND wait_event = 'advisory' AND query ILIKE '%withdrawal:tenant:%'") < 1) {
                assertThat(System.nanoTime()).as("la solicitud espera el bloqueo de la institución").isLessThan(deadline);
                assertThat(pending.isDone()).as("la solicitud no debe terminar sin el bloqueo").isFalse();
                Thread.onSpinWait();
            }
            holder.commit();
            Withdrawal w = pending.get(30, TimeUnit.SECONDS);
            assertThat(w.grossCents()).isEqualTo(5_000);
        } finally {
            pool.shutdownNow();
        }
        assertThat(ledgerSum(t.tenantId())).isZero();
    }

    @Test
    void cancelReturnsTheMoneyOnceAndIsIdempotent() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        WithdrawalService.Result r = service.cancel(t.tenantId(), t.adminUserId(), w.id());
        assertThat(r.changed()).isTrue();
        assertThat(r.withdrawal().status()).isEqualTo(WithdrawalStatus.CANCELLED);
        assertThat(service.cancel(t.tenantId(), t.adminUserId(), w.id()).changed()).isFalse();
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isEqualTo(1);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        TestFixtures.ProvisionedTenant other = provision("wdo");
        assertCode(() -> service.cancel(other.tenantId(), other.adminUserId(), w.id()), ErrorCode.NOT_FOUND);
        assertThat(request(10_000).status()).isEqualTo(WithdrawalStatus.REQUESTED);   // lo devuelto se puede volver a pedir
    }

    @Test
    void anotherTenantCannotCancelAnOpenRequestNorSeeIt() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        TestFixtures.ProvisionedTenant other = provision("wdx");
        assertCode(() -> service.cancel(other.tenantId(), other.adminUserId(), w.id()), ErrorCode.NOT_FOUND);
        assertCode(() -> service.cancel(t.tenantId(), t.adminUserId(), UUID.randomUUID()), ErrorCode.NOT_FOUND);
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isZero();
        assertThat(service.history(other.tenantId(), 0, 20)).isEmpty();
        assertThat(service.summary(other.tenantId()).open()).isNull();
    }

    @Test
    void requestsPerTenantAreLimitedPerDay() {
        setMin(100);
        credit(t.tenantId(), 100_000);
        for (int i = 0; i < WithdrawalService.REQUESTS_PER_DAY; i++) {
            Withdrawal w = request(100);
            service.cancel(t.tenantId(), t.adminUserId(), w.id());
        }
        assertThatThrownBy(() -> request(100)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
            assertThat((Long) e.properties().get("retryAfterSeconds")).isBetween(1L, 86_400L);
        });
    }

    @Test
    void anyAmountIsWithdrawnInFullWithoutRounding() {
        setMin(100);
        credit(t.tenantId(), 1_000);
        Withdrawal w = request(105);
        assertThat(w.commissionCents()).isZero();
        assertThat(w.netCents()).isEqualTo(105);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(1_000 - 105);
    }

    @Test
    void bankDestinationIsEncryptedAtRestAndOnlyTheServiceReadsItBack() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, currentPct(), WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        assertThat(w.destinationHint()).isEqualTo("···· 5566");
        assertThat(superuserCount("""
                SELECT count(*) FROM withdrawal WHERE id = '%s' AND (position(convert_to('%s', 'UTF8') in destination_enc) > 0
                   OR position(convert_to('%s', 'UTF8') in destination_enc) > 0 OR destination_hint LIKE '%%%s%%')"""
                .formatted(w.id(), ACCOUNT, DOCUMENT, ACCOUNT))).isZero();
        Destination d = service.destination(w.id()).destination();
        assertThat(d.accountNumber()).isEqualTo(ACCOUNT);
        assertThat(d.documentId()).isEqualTo(DOCUMENT);
    }

    /** Q4: el dato autenticado liga el cifrado a su institución y a su retiro; copiado a otra fila (aunque sea de la misma institución) no abre. */
    @Test
    void theSealedDestinationIsBoundToItsTenantAndWithdrawal() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, currentPct(), WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        byte[] sealed = withdrawals.destinationOf(w.id()).orElseThrow();
        assertThat(box.open(WithdrawalService.context(t.tenantId(), w.id()), sealed)).contains(ACCOUNT);
        TestFixtures.ProvisionedTenant other = provision("wdk");
        assertThatThrownBy(() -> box.open(WithdrawalService.context(other.tenantId(), w.id()), sealed)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> box.open(WithdrawalService.context(t.tenantId(), UUID.randomUUID()), sealed)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> box.open("withdrawal:" + w.id(), sealed)).isInstanceOf(IllegalStateException.class);
        assertCode(() -> service.destination(UUID.randomUUID()), ErrorCode.NOT_FOUND);
    }

    /** F1: un destino que no abre es un resultado tipado (nunca el texto de la excepción) y la lectura queda registrada igual. */
    @Test
    void anUnreadableOrKeylessDestinationIsATypedOutcomeAndTheReadIsStillRecorded() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, currentPct(), WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        WithdrawalService.DestinationRead ok = service.destination(w.id());
        assertThat(ok.readable()).isTrue();
        assertThat(ok.destination().accountNumber()).isEqualTo(ACCOUNT);
        // sin clave maestra en este proceso
        SecretBox keyless = new SecretBox() {
            @Override public boolean available() { return false; }
            @Override public byte[] seal(String context, String plaintext) { throw new IllegalStateException("SETTINGS_MASTER_KEY is not configured"); }
            @Override public String open(String context, byte[] sealed) { throw new IllegalStateException("SETTINGS_MASTER_KEY is not configured"); }
        };
        WithdrawalService noKey = new WithdrawalService(withdrawals, withdrawalLedger, tenantBalance, withdrawalSettings, destinations, keyless, notifier,
                settings, txManager);
        WithdrawalService.DestinationRead unavailable = noKey.readDestination(w.id(), rootId);
        assertThat(unavailable.destination()).isNull();
        assertThat(unavailable.issue()).isEqualTo(WithdrawalService.DestinationIssue.WITHDRAWAL_UNAVAILABLE);
        // alterado: open() falla
        byte[] tampered = withdrawals.destinationOf(w.id()).orElseThrow();
        tampered[tampered.length - 1] ^= 1;
        jdbc().sql("UPDATE withdrawal SET destination_enc = :e WHERE id = :id").param("e", tampered).param("id", w.id()).update();
        WithdrawalService.DestinationRead unreadable = service.readDestination(w.id(), rootId);
        assertThat(unreadable.destination()).isNull();
        assertThat(unreadable.readable()).isFalse();
        assertThat(unreadable.issue()).isEqualTo(WithdrawalService.DestinationIssue.DESTINATION_UNREADABLE);
        assertThat(withdrawals.events(w.id())).filteredOn(e -> e.action().equals("DESTINATION_READ")).extracting(WithdrawalStore.Event::detail)
                .containsExactly("unavailable", "unreadable");
    }

    @Test
    void invalidDestinationsAreRejectedBeforeAnythingIsWritten() {
        credit(t.tenantId(), 10_000);
        assertCode(() -> service.request(t.tenantId(), t.adminUserId(), 5_000, currentPct(), WithdrawalMethod.BANK, DestinationsTest.bank("12")), ErrorCode.VALIDATION);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).isEmpty();
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
    }
}
