package cloud.aulasvirtuales.lms.pagoplux.internal;

import static cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.MANUAL_REVIEW_PREFIX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.ClaimResult;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pedidos de pago (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2 y §4.5). {@code payment_intent} es global, pero tiene
 * {@code tenant_id} con cascada: los pedidos son de la institución {@link #t} de la base y se borran con ella al terminar la prueba.
 */
class PaymentIntentStoreTest extends BillingTestSupport {

    @Autowired PaymentIntentStore intents;
    @Autowired PlatformTransactionManager txManager;

    /** Con la precisión de la base (microsegundos) para poder comparar lo leído con lo escrito. */
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

    private static String tx() { return "tx-" + UUID.randomUUID(); }

    /** Cada prueba usa su propia identificación: los candidatos se buscan en una tabla global. */
    private static String hash() { return "hash-" + UUID.randomUUID(); }

    private Intent insert(String status, int amount, String payerHash, Instant created, Instant expires, String transactionId) {
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), null, "PLAN", "BASIC:MONTHLY", amount, amount, 0, "Plan Básico", payerHash, status,
                transactionId, null, expires, null, null, created, created, null);
        intents.insert(i);
        return i;
    }

    private Intent insert(String status) { return insert(status, 2500, hash(), now, now.plus(Duration.ofHours(2)), null); }

    private Intent pending() { return insert("PENDING"); }

    private Intent reload(Intent i) { return intents.byId(i.id()).orElseThrow(); }

    /** Un pago PagoPlux ya asentado (la FK de {@code payment_ref} lo exige); cae con la institución. */
    private UUID payment() {
        UUID id = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, provider, external_ref) VALUES ('%s', '%s', 'PLATFORM_PLAN', 2500, 'COMPLETED', now(), 'PAGOPLUX', '%s')"
                .formatted(id, t.tenantId(), tx()));
        return id;
    }

    @Test
    void insertedIntentReadsBackById() {
        String payerHash = hash();
        UUID payer = UUID.randomUUID();
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), payer, "PACK", "AI_100", 1500, 1500, 0, "Paquete de IA", payerHash, "PENDING",
                null, null, now.plus(Duration.ofHours(2)), null, null, now, now, null);

        intents.insert(i);

        assertThat(intents.byId(i.id())).contains(i);
        assertThat(intents.byId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void claimIsUniqueAcrossIntents() {
        Intent first = pending();
        Intent second = pending();
        String tx = tx();

        assertThat(intents.claim(first.id(), tx)).isEqualTo(ClaimResult.CLAIMED);
        assertThat(intents.claim(second.id(), tx)).isEqualTo(ClaimResult.TRANSACTION_TAKEN);

        assertThat(intents.byTransactionId(tx)).map(Intent::id).contains(first.id());
        Intent claimed = reload(first);
        assertThat(claimed.status()).isEqualTo("CLAIMED");
        assertThat(claimed.transactionId()).isEqualTo(tx);
        assertThat(claimed.claimedAt()).isNotNull();
        // el almacén solo informa del choque: marcar REVIEW el segundo pedido es decisión del servicio
        Intent loser = reload(second);
        assertThat(loser.status()).isEqualTo("PENDING");
        assertThat(loser.transactionId()).isNull();
        assertThat(intents.byTransactionId(tx())).isEmpty();
    }

    @Test
    void claimTwiceSameIntentIsSameClaim() {
        Intent i = pending();
        String tx = tx();

        assertThat(intents.claim(i.id(), tx)).isEqualTo(ClaimResult.CLAIMED);
        Instant claimedAt = reload(i).claimedAt();

        assertThat(intents.claim(i.id(), tx)).isEqualTo(ClaimResult.SAME_CLAIM);
        // el reclamo repetido no toca nada
        assertThat(reload(i).claimedAt()).isEqualTo(claimedAt);
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
    }

    @Test
    void claimAcceptsPendingAndExpiredOnly() {
        for (String status : List.of("PENDING", "EXPIRED")) {
            Intent i = insert(status);
            assertThat(intents.claim(i.id(), tx())).as(status).isEqualTo(ClaimResult.CLAIMED);
            assertThat(reload(i).status()).as(status).isEqualTo("CLAIMED");
        }
        for (String status : List.of("SETTLING", "PAID", "REVIEW")) {
            Intent i = insert(status);
            assertThat(intents.claim(i.id(), tx())).as(status).isEqualTo(ClaimResult.NOT_CLAIMABLE);
            assertThat(reload(i).status()).as(status).isEqualTo(status);
            assertThat(reload(i).transactionId()).as(status).isNull();
        }
        assertThat(intents.claim(UUID.randomUUID(), tx())).isEqualTo(ClaimResult.NOT_CLAIMABLE);
    }

    @Test
    void claimedIntentCannotSwitchToAnotherTransaction() {
        Intent i = pending();
        String first = tx();
        intents.claim(i.id(), first);

        assertThat(intents.claim(i.id(), tx())).isEqualTo(ClaimResult.NOT_CLAIMABLE);

        assertThat(reload(i).transactionId()).isEqualTo(first);
    }

    @Test
    void lateClaimOfAnAlreadySettledIntentIsSameClaim() {
        // el aviso llegó primero y liquidó: el reclamo del navegador, tarde, es el mismo y no cambia nada
        Intent i = pending();
        String tx = tx();
        intents.claim(i.id(), tx);
        assertThat(intents.startSettling(i.id())).isTrue();
        assertThat(intents.markPaid(i.id(), payment(), now)).isTrue();

        assertThat(intents.claim(i.id(), tx)).isEqualTo(ClaimResult.SAME_CLAIM);
        assertThat(reload(i).status()).isEqualTo("PAID");
    }

    @Test
    void concurrentClaimsOfTheSameTransactionLeaveExactlyOneOwner() throws Exception {
        // sin serializar los reclamos, el índice único haría fallar al segundo con una excepción en vez de un TRANSACTION_TAKEN
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 15; round++) {
                Intent a = pending();
                Intent b = pending();
                String tx = tx();
                CountDownLatch go = new CountDownLatch(1);
                List<Future<ClaimResult>> results = new ArrayList<>();
                for (Intent i : List.of(a, b)) {
                    Callable<ClaimResult> claim = () -> {
                        go.await();
                        return intents.claim(i.id(), tx);
                    };
                    results.add(pool.submit(claim));
                }
                go.countDown();

                List<ClaimResult> outcome = new ArrayList<>();
                for (Future<ClaimResult> f : results) outcome.add(f.get(30, TimeUnit.SECONDS));

                assertThat(outcome).containsExactlyInAnyOrder(ClaimResult.CLAIMED, ClaimResult.TRANSACTION_TAKEN);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void startSettlingGatesOnStatus() {
        Intent i = pending();

        assertThat(intents.startSettling(i.id())).isTrue();
        assertThat(intents.startSettling(i.id())).isFalse();
        assertThat(reload(i).status()).isEqualTo("SETTLING");
        assertThat(intents.startSettling(UUID.randomUUID())).isFalse();
    }

    @Test
    void startSettlingAcceptsEveryOpenStatusAndNeverARepeatedOne() {
        // un aviso válido liquida aunque el pedido haya caducado o esté en revisión; uno ya liquidado o liquidándose no se repite
        for (String status : List.of("PENDING", "CLAIMED", "EXPIRED", "REVIEW")) {
            Intent i = insert(status);
            assertThat(intents.startSettling(i.id())).as(status).isTrue();
            assertThat(reload(i).status()).as(status).isEqualTo("SETTLING");
        }
        for (String status : List.of("SETTLING", "PAID")) {
            Intent i = insert(status);
            assertThat(intents.startSettling(i.id())).as(status).isFalse();
            assertThat(reload(i).status()).as(status).isEqualTo(status);
        }
    }

    @Test
    void markPaidOnlyFromSettling() {
        Intent i = pending();
        UUID payment = payment();
        Instant paidAt = now.minus(Duration.ofMinutes(3));

        // sin haber empezado a liquidar no hay nada que cerrar
        assertThat(intents.markPaid(i.id(), payment, paidAt)).isFalse();
        assertThat(reload(i).status()).isEqualTo("PENDING");

        intents.startSettling(i.id());
        assertThat(intents.markPaid(i.id(), payment, paidAt)).isTrue();

        Intent paid = reload(i);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.paymentRef()).isEqualTo(payment);
        assertThat(paid.paidAt()).isEqualTo(paidAt);
        // y solo una vez
        assertThat(intents.markPaid(i.id(), payment, paidAt)).isFalse();
    }

    @Test
    void markReviewKeepsTheNoteAndTheTransactionButNeverUndoesASettlement() {
        Intent claimed = pending();
        String tx = tx();
        intents.claim(claimed.id(), tx);

        intents.markReview(claimed.id(), "monto distinto");

        Intent review = reload(claimed);
        assertThat(review.status()).isEqualTo("REVIEW");
        assertThat(review.note()).isEqualTo("monto distinto");
        assertThat(review.transactionId()).isEqualTo(tx);

        // un pedido que se está liquidando o ya pagado no vuelve a revisión
        for (String status : List.of("SETTLING", "PAID")) {
            Intent i = insert(status);
            intents.markReview(i.id(), "no debe aplicarse");
            assertThat(reload(i).status()).as(status).isEqualTo(status);
            assertThat(reload(i).note()).as(status).isNull();
        }
    }

    @Test
    void stateTransitionsAreDurableWhenTheCallerRollsBack() {
        // cada transición es una transacción corta propia (spec §4.5): lo hecho fuera de la transacción del llamador no se pierde con ella
        Intent settling = pending();
        Intent review = pending();
        Intent toPay = insert("SETTLING");
        UUID payment = payment();

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            assertThat(intents.startSettling(settling.id())).isTrue();
            intents.markReview(review.id(), "choque");
            assertThat(intents.markPaid(toPay.id(), payment, now)).isTrue();
            status.setRollbackOnly();
        });

        assertThat(reload(settling).status()).isEqualTo("SETTLING");
        assertThat(reload(review).status()).isEqualTo("REVIEW");
        assertThat(reload(toPay).status()).isEqualTo("PAID");
    }

    @Test
    void candidatesFilterByAmountHashAndWindow() {
        String payerHash = hash();
        Instant paidAt = now;
        Duration day = Duration.ofHours(24);
        Instant expires = now.plus(Duration.ofHours(2));
        String noticeTx = tx();
        Intent pending = insert("PENDING", 2500, payerHash, paidAt.minus(Duration.ofHours(1)), expires, null);
        // sin transacción: también los caducados y en revisión (caducar no dice qué pedido se pagó)
        Intent claimedWithoutTx = insert("CLAIMED", 2500, payerHash, paidAt.minus(Duration.ofHours(2)), expires, null);
        Intent expired = insert("EXPIRED", 2500, payerHash, paidAt.minus(Duration.ofHours(3)), expires, null);
        Intent review = insert("REVIEW", 2500, payerHash, paidAt.minus(Duration.ofHours(3)), expires, null);
        // con la transacción de este mismo aviso
        Intent sameTx = insert("CLAIMED", 2500, payerHash, paidAt.minus(Duration.ofHours(2)), expires, noticeTx);
        // los bordes de la ventana entran: creado justo en el momento del pago y justo 24 h antes
        Intent atPaidAt = insert("PENDING", 2500, payerHash, paidAt, expires, null);
        Intent atWindowStart = insert("PENDING", 2500, payerHash, paidAt.minus(day), expires, null);
        // fuera: otro monto, otra identificación, creado después del pago, creado hace más de 24 h
        insert("PENDING", 3000, payerHash, paidAt.minus(Duration.ofHours(1)), expires, null);
        insert("PENDING", 2500, hash(), paidAt.minus(Duration.ofHours(1)), expires, null);
        insert("PENDING", 2500, payerHash, paidAt.plusSeconds(1), expires, null);
        insert("PENDING", 2500, payerHash, paidAt.minus(day).minusSeconds(1), expires, null);
        // fuera: tomaron OTRA transacción, en cualquier estado
        for (String status : List.of("CLAIMED", "EXPIRED", "REVIEW")) insert(status, 2500, payerHash, paidAt.minus(Duration.ofHours(1)), expires, tx());
        // fuera: en liquidación o pagados nunca cuentan
        for (String status : List.of("SETTLING", "PAID")) insert(status, 2500, payerHash, paidAt.minus(Duration.ofHours(1)), expires, null);

        List<Intent> found = intents.candidates(2500, payerHash, paidAt, noticeTx);

        assertThat(found).extracting(Intent::id).containsExactlyInAnyOrder(pending.id(), claimedWithoutTx.id(), expired.id(), review.id(), sameTx.id(),
                atPaidAt.id(), atWindowStart.id());
    }

    /** Un importe propio de la prueba: {@link PaymentIntentStore#inboxCandidates} no filtra por pagador y la tabla es global. */
    private static int uniqueAmount() { return 100_000 + java.util.concurrent.ThreadLocalRandom.current().nextInt(1_000_000); }

    @Test
    void inboxCandidatesUseTheMatchingRuleWithoutTheIdentificationNewestFirst() {
        int amount = uniqueAmount();
        Instant paidAt = now;
        Duration day = Duration.ofHours(24);
        Instant expires = now.plus(Duration.ofHours(2));
        String noticeTx = tx();
        // de cualquier pagador: el superadministrador decide la identificación
        Intent pending = insert("PENDING", amount, hash(), paidAt.minus(Duration.ofHours(1)), expires, null);
        Intent claimedWithoutTx = insert("CLAIMED", amount, hash(), paidAt.minus(Duration.ofHours(2)), expires, null);
        Intent expired = insert("EXPIRED", amount, hash(), paidAt.minus(Duration.ofHours(3)), expires, null);
        Intent review = insert("REVIEW", amount, hash(), paidAt.minus(Duration.ofHours(4)), expires, null);
        Intent sameTx = insert("CLAIMED", amount, hash(), paidAt.minus(Duration.ofHours(5)), expires, noticeTx);
        Intent atWindowStart = insert("PENDING", amount, hash(), paidAt.minus(day), expires, null);
        // fuera: otro monto, creado después del pago o antes de la ventana, con otra transacción, en liquidación o pagado
        insert("PENDING", amount + 1, hash(), paidAt.minus(Duration.ofHours(1)), expires, null);
        insert("PENDING", amount, hash(), paidAt.plusSeconds(1), expires, null);
        insert("PENDING", amount, hash(), paidAt.minus(day).minusSeconds(1), expires, null);
        for (String status : List.of("CLAIMED", "EXPIRED", "REVIEW")) insert(status, amount, hash(), paidAt.minus(Duration.ofHours(1)), expires, tx());
        for (String status : List.of("SETTLING", "PAID")) insert(status, amount, hash(), paidAt.minus(Duration.ofHours(1)), expires, null);

        List<Intent> found = intents.inboxCandidates(amount, paidAt, noticeTx, 20);

        assertThat(found).extracting(Intent::id).containsExactly(pending.id(), claimedWithoutTx.id(), expired.id(), review.id(), sameTx.id(), atWindowStart.id());
        assertThat(intents.inboxCandidates(amount, paidAt, noticeTx, 2)).extracting(Intent::id).containsExactly(pending.id(), claimedWithoutTx.id());
    }

    private Intent claimedAt(String status, Instant claimedAt, Instant created) {
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), null, "PLAN", "BASIC:MONTHLY", 2500, 2500, 0, "Plan Básico", hash(), status, tx(), null,
                created.plus(Duration.ofHours(2)), claimedAt, null, created, Instant.now(), null);
        intents.insert(i);
        return i;
    }

    @Test
    void stuckListsClaimedAndSettlingPastTheirThresholdsOldestFirst() {
        Instant claimedBefore = now.minus(Duration.ofMinutes(15));
        Instant settlingBefore = now.minus(Duration.ofMinutes(30));
        Instant created = now.minus(Duration.ofHours(3));
        Intent oldSettling = claimedAt("SETTLING", now.minus(Duration.ofMinutes(45)), created);
        Intent oldClaimed = claimedAt("CLAIMED", now.minus(Duration.ofMinutes(20)), created);
        // un SETTLING sin reclamo (casado desde EXPIRED o REVIEW) cuenta desde su creación
        Intent settlingWithoutClaim = claimedAt("SETTLING", null, now.minus(Duration.ofMinutes(40)));
        // dentro de su plazo: el reintento renueva updated_at, así que la antigüedad se mide desde el reclamo
        Intent freshClaimed = claimedAt("CLAIMED", now.minus(Duration.ofMinutes(5)), created);
        Intent freshSettling = claimedAt("SETTLING", now.minus(Duration.ofMinutes(20)), created);
        // otros estados nunca
        Intent review = claimedAt("REVIEW", now.minus(Duration.ofHours(2)), created);
        Intent paid = claimedAt("PAID", now.minus(Duration.ofHours(2)), created);
        Intent pending = insert("PENDING", 2500, hash(), created, now.minus(Duration.ofHours(1)), null);

        List<UUID> found = intents.stuck(claimedBefore, settlingBefore, 1000).stream().map(Intent::id).toList();

        assertThat(found).contains(oldSettling.id(), oldClaimed.id(), settlingWithoutClaim.id())
                .doesNotContain(freshClaimed.id(), freshSettling.id(), review.id(), paid.id(), pending.id());
        assertThat(found.indexOf(oldSettling.id())).isLessThan(found.indexOf(settlingWithoutClaim.id()));
        assertThat(found.indexOf(settlingWithoutClaim.id())).isLessThan(found.indexOf(oldClaimed.id()));
        assertThat(intents.stuck(claimedBefore, settlingBefore, 1)).hasSize(1);
    }

    @Test
    void createdLastHourForRefCountsOnlyThatPurposeAndReferenceOfTheInstitution() {
        Instant expires = now.plus(Duration.ofHours(2));
        insert("PENDING", 2500, hash(), now.minus(Duration.ofMinutes(5)), expires, null);   // PLAN BASIC:MONTHLY
        insert("PENDING", 2500, hash(), now.minus(Duration.ofMinutes(3)), expires, null);
        insert("PENDING", 2500, hash(), now.minus(Duration.ofMinutes(61)), expires, null);   // fuera de la hora
        intents.insert(new Intent(UUID.randomUUID(), t.tenantId(), null, "PLAN", "PRO:MONTHLY", 2500, 2500, 0, "Plan Pro", hash(), "PENDING", null, null, expires,
                null, null, now, now, null));

        assertThat(intents.createdLastHourForRef(t.tenantId(), "PLAN", "BASIC:MONTHLY", 10)).hasSize(2).isSorted();
        assertThat(intents.createdLastHourForRef(t.tenantId(), "PLAN", "PRO:MONTHLY", 10)).hasSize(1);
        assertThat(intents.createdLastHourForRef(t.tenantId(), "PACK", "BASIC:MONTHLY", 10)).isEmpty();
        assertThat(intents.createdLastHourForRef(UUID.randomUUID(), "PLAN", "BASIC:MONTHLY", 10)).isEmpty();
        assertThat(intents.createdLastHourForRef(t.tenantId(), "PLAN", "BASIC:MONTHLY", 1)).hasSize(1);
    }

    @Test
    void candidatesAreUnchangedByExpiryAndReview() {
        // el conjunto es monótono: caducar o pasar a revisión no saca a nadie; solo tomar otra transacción
        String payerHash = hash();
        Instant created = now.minus(Duration.ofHours(3));
        Intent a = insert("PENDING", 2500, payerHash, created, now.minus(Duration.ofMinutes(1)), null);
        Intent b = insert("PENDING", 2500, payerHash, created, now.plus(Duration.ofHours(1)), null);
        String noticeTx = tx();

        intents.expireOlderThan(Instant.now());
        assertThat(reload(a).status()).isEqualTo("EXPIRED");
        assertThat(intents.candidates(2500, payerHash, now, noticeTx)).extracting(Intent::id).containsExactlyInAnyOrder(a.id(), b.id());

        intents.markReview(b.id(), "revisión");
        assertThat(intents.candidates(2500, payerHash, now, noticeTx)).extracting(Intent::id).containsExactlyInAnyOrder(a.id(), b.id());

        intents.assignTransaction(a.id(), tx());
        assertThat(intents.candidates(2500, payerHash, now, noticeTx)).extracting(Intent::id).containsExactly(b.id());
    }

    @Test
    void expireOnlyPendingPastTtl() {
        Instant past = now.minus(Duration.ofMinutes(5));
        Instant future = now.plus(Duration.ofHours(1));
        Intent overdue = insert("PENDING", 2500, hash(), now.minus(Duration.ofHours(3)), past, null);
        Intent open = insert("PENDING", 2500, hash(), now, future, null);
        // solo caducan los PENDING: uno ya reclamado o en liquidación espera su aviso aunque pase el plazo
        Intent claimed = insert("CLAIMED", 2500, hash(), now.minus(Duration.ofHours(3)), past, tx());
        Intent settling = insert("SETTLING", 2500, hash(), now.minus(Duration.ofHours(3)), past, tx());
        Intent review = insert("REVIEW", 2500, hash(), now.minus(Duration.ofHours(3)), past, tx());

        int expired = intents.expireOlderThan(Instant.now());

        assertThat(expired).isGreaterThanOrEqualTo(1);
        assertThat(reload(overdue).status()).isEqualTo("EXPIRED");
        assertThat(reload(open).status()).isEqualTo("PENDING");
        assertThat(reload(claimed).status()).isEqualTo("CLAIMED");
        assertThat(reload(settling).status()).isEqualTo("SETTLING");
        assertThat(reload(review).status()).isEqualTo("REVIEW");
        // y ya no vuelve a contarse
        assertThat(intents.expireOlderThan(Instant.now())).isZero();
    }

    @Test
    void stuckSettlingListsOnlyOldSettling() {
        // created_at = updated_at = el instante dado (el almacén respeta lo que trae el registro)
        Instant expires = now.plus(Duration.ofHours(2));
        Intent stuck = insert("SETTLING", 2500, hash(), now.minus(Duration.ofMinutes(10)), expires, null);
        Intent fresh = insert("SETTLING", 2500, hash(), now.minus(Duration.ofSeconds(30)), expires, null);
        Intent oldPending = insert("PENDING", 2500, hash(), now.minus(Duration.ofMinutes(10)), expires, null);

        List<Intent> found = intents.stuckSettling(now.minus(Duration.ofMinutes(2)));

        assertThat(found).extracting(Intent::id).contains(stuck.id()).doesNotContain(fresh.id(), oldPending.id());
        assertThat(found).extracting(Intent::status).containsOnly("SETTLING");
    }

    @Test
    void claimRejectsAMissingTransactionId() {
        Intent i = pending();

        for (String blank : new String[] {null, "", "   "}) {
            assertThatThrownBy(() -> intents.claim(i.id(), blank)).as("[%s]", blank).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(reload(i).status()).isEqualTo("PENDING");
        assertThat(reload(i).transactionId()).isNull();
    }

    @Test
    void assignTransactionAcceptsOpenIntentsWithoutTransaction() {
        // el casado sin reclamo y la bandeja del portal: PENDING pasa a CLAIMED; CLAIMED sin transacción, EXPIRED y REVIEW conservan su estado
        Intent pending = pending();
        String tx = tx();
        assertThat(intents.assignTransaction(pending.id(), tx)).isEqualTo(ClaimResult.CLAIMED);
        assertThat(reload(pending).status()).isEqualTo("CLAIMED");
        assertThat(reload(pending).transactionId()).isEqualTo(tx);
        assertThat(reload(pending).claimedAt()).isNotNull();

        for (String status : List.of("CLAIMED", "EXPIRED", "REVIEW")) {
            Intent i = insert(status);
            String other = tx();
            assertThat(intents.assignTransaction(i.id(), other)).as(status).isEqualTo(ClaimResult.CLAIMED);
            assertThat(reload(i).status()).as(status).isEqualTo(status);
            assertThat(reload(i).transactionId()).as(status).isEqualTo(other);
        }
    }

    @Test
    void assignTransactionRespectsTheOwnerAndTheSettledStates() {
        Intent owner = pending();
        String tx = tx();
        intents.claim(owner.id(), tx);

        assertThat(intents.assignTransaction(owner.id(), tx)).isEqualTo(ClaimResult.SAME_CLAIM);
        assertThat(intents.assignTransaction(pending().id(), tx)).isEqualTo(ClaimResult.TRANSACTION_TAKEN);
        // ya tiene otra transacción, o se está liquidando o ya está pagado: no se toca
        assertThat(intents.assignTransaction(owner.id(), tx())).isEqualTo(ClaimResult.NOT_CLAIMABLE);
        for (String status : List.of("SETTLING", "PAID")) {
            Intent i = insert(status);
            assertThat(intents.assignTransaction(i.id(), tx())).as(status).isEqualTo(ClaimResult.NOT_CLAIMABLE);
            assertThat(reload(i).transactionId()).as(status).isNull();
        }
        assertThat(intents.assignTransaction(UUID.randomUUID(), tx())).isEqualTo(ClaimResult.NOT_CLAIMABLE);
        assertThatThrownBy(() -> intents.assignTransaction(owner.id(), " ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(reload(owner).transactionId()).isEqualTo(tx);
    }

    @Test
    void noteSettlingWritesTheNoteWithoutChangingTheStatus() {
        Intent settling = insert("SETTLING");
        Intent open = pending();

        intents.noteSettling(settling.id(), "java.lang.IllegalStateException");
        intents.noteSettling(open.id(), "no debe aplicarse");

        assertThat(reload(settling).status()).isEqualTo("SETTLING");
        assertThat(reload(settling).note()).isEqualTo("java.lang.IllegalStateException");
        // solo en un pedido que se está liquidando
        assertThat(reload(open).note()).isNull();
    }

    @Test
    void reviewSettlingMovesOnlyASettlingIntentToReview() {
        // conflicto permanente del consumidor: SETTLING → REVIEW con el código, conservando la transacción
        String tx = tx();
        Intent settling = insert("SETTLING", 2500, hash(), now, now.plus(Duration.ofHours(2)), tx);

        assertThat(intents.reviewSettling(settling.id(), "BILLING_STATE")).isTrue();

        Intent review = reload(settling);
        assertThat(review.status()).isEqualTo("REVIEW");
        assertThat(review.note()).isEqualTo("BILLING_STATE");
        assertThat(review.transactionId()).isEqualTo(tx);
        assertThat(intents.reviewSettling(settling.id(), "otra")).isFalse();
        // nada fuera de SETTLING: ni un pedido abierto ni uno pagado
        for (String status : List.of("PENDING", "CLAIMED", "PAID", "EXPIRED")) {
            Intent i = insert(status);
            assertThat(intents.reviewSettling(i.id(), "no debe aplicarse")).as(status).isFalse();
            assertThat(reload(i).status()).as(status).isEqualTo(status);
            assertThat(reload(i).note()).as(status).isNull();
        }
        assertThat(intents.reviewSettling(UUID.randomUUID(), "x")).isFalse();
    }

    @Test
    void retakeSettlingGatesARetryOnAStuckIntent() {
        Instant expires = now.plus(Duration.ofHours(2));
        Intent stuck = insert("SETTLING", 2500, hash(), now.minus(Duration.ofMinutes(10)), expires, tx());
        Intent fresh = insert("SETTLING", 2500, hash(), now.minus(Duration.ofSeconds(10)), expires, tx());
        Intent oldPending = insert("PENDING", 2500, hash(), now.minus(Duration.ofMinutes(10)), expires, null);
        Instant older = now.minus(Duration.ofMinutes(2));

        assertThat(intents.retakeSettling(stuck.id(), older)).isTrue();
        // el que lo retoma renueva updated_at: un segundo reintento simultáneo no lo vuelve a tomar
        assertThat(intents.retakeSettling(stuck.id(), older)).isFalse();
        assertThat(intents.retakeSettling(fresh.id(), older)).isFalse();
        assertThat(intents.retakeSettling(oldPending.id(), older)).isFalse();
        assertThat(reload(stuck).status()).isEqualTo("SETTLING");
    }

    @Test
    void sendClaimedToReviewOnlyMovesAStuckClaimedOrder() {
        // «Enviar a revisión» (ola 2, R6): solo un CLAIMED reclamado antes del umbral, medido como en «atascados» (el reclamo o, sin él, la creación)
        Instant claimedBefore = now.minus(Duration.ofMinutes(15));
        Instant created = now.minus(Duration.ofHours(3));
        Intent stuck = claimedAt("CLAIMED", now.minus(Duration.ofMinutes(20)), created);
        Intent stuckWithoutClaimDate = claimedAt("CLAIMED", null, now.minus(Duration.ofMinutes(40)));
        Intent fresh = claimedAt("CLAIMED", now.minus(Duration.ofMinutes(5)), created);
        // ningún otro estado, por antiguo que sea: nunca degrada un SETTLING ni un PAID, ni toca uno que ya espera a una persona
        List<Intent> others = List.of(claimedAt("SETTLING", now.minus(Duration.ofMinutes(45)), created), claimedAt("PAID", now.minus(Duration.ofHours(2)), created),
                claimedAt("REVIEW", now.minus(Duration.ofHours(2)), created), claimedAt("EXPIRED", now.minus(Duration.ofHours(2)), created),
                claimedAt("PENDING", null, created));
        String note = "El pagador no recibió el comprobante";

        assertThat(intents.sendClaimedToReview(stuck.id(), claimedBefore, note)).isTrue();

        Intent review = reload(stuck);
        assertThat(review.status()).isEqualTo("REVIEW");
        // el almacén antepone el prefijo: una revisión pedida por una persona se distingue de un desajuste automático
        assertThat(review.note()).isEqualTo(MANUAL_REVIEW_PREFIX + note);
        // conserva la transacción y el reclamo: un aviso PAGADO posterior aún lo liquida (startSettling admite REVIEW)
        assertThat(review.transactionId()).isEqualTo(stuck.transactionId());
        assertThat(review.claimedAt()).isEqualTo(stuck.claimedAt());
        assertThat(review.updatedAt()).isAfter(stuck.updatedAt());
        assertThat(intents.sendClaimedToReview(stuckWithoutClaimDate.id(), claimedBefore, note)).isTrue();
        assertThat(reload(stuckWithoutClaimDate).status()).isEqualTo("REVIEW");

        // dentro del plazo, ya enviado (REVIEW) o inexistente: no cambia nada y responde false
        assertThat(intents.sendClaimedToReview(fresh.id(), claimedBefore, note)).isFalse();
        assertThat(reload(fresh).status()).isEqualTo("CLAIMED");
        assertThat(reload(fresh).note()).isNull();
        assertThat(intents.sendClaimedToReview(stuck.id(), claimedBefore, "otra nota")).isFalse();
        assertThat(reload(stuck).note()).isEqualTo(MANUAL_REVIEW_PREFIX + note);
        assertThat(intents.sendClaimedToReview(UUID.randomUUID(), claimedBefore, note)).isFalse();
        for (Intent i : others) {
            assertThat(intents.sendClaimedToReview(i.id(), claimedBefore, note)).as(i.status()).isFalse();
            assertThat(reload(i).status()).as(i.status()).isEqualTo(i.status());
            assertThat(reload(i).note()).as(i.status()).isNull();
        }
    }

    @Test
    void inReviewListsOnlyReviewNewestFirstWithinTheLimit() {
        Instant expires = now.plus(Duration.ofHours(2));
        Intent older = insert("REVIEW", 2500, hash(), now.minus(Duration.ofMinutes(10)), expires, null);
        Intent newer = insert("REVIEW", 2500, hash(), now.minus(Duration.ofMinutes(1)), expires, null);
        Intent pending = pending();

        List<UUID> ids = intents.inReview(1000).stream().map(Intent::id).toList();

        assertThat(ids).contains(older.id(), newer.id()).doesNotContain(pending.id());
        assertThat(ids.indexOf(newer.id())).isLessThan(ids.indexOf(older.id()));
        assertThat(intents.inReview(1000)).extracting(Intent::status).containsOnly("REVIEW");
        assertThat(intents.inReview(1)).hasSize(1);
    }
}
