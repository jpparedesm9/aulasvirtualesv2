package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.RecordingPurposeHandler;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Tarea programada de PagoPlux (spec §4.5): caduca los pedidos {@code PENDING} sin aviso pasado su plazo y reintenta las liquidaciones a
 * medias, en una sola réplica a la vez (candado de sesión {@code pagoplux:expire}). Los pedidos caen con la institución de la prueba.
 */
class IntentExpiryJobTest extends BillingTestSupport {

    private static final String TX_PREFIX = "expiry-test-";

    @Autowired IntentExpiryJob job;
    @Autowired PaymentIntentStore intents;
    @Autowired PagoPluxEventStore events;
    @Autowired RecordingPurposeHandler handler;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

    @BeforeEach
    void setUpPagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        handler.reset();
        handler.arm("PLAN", 700);
    }

    @AfterEach
    void tearDownPagoPlux() {
        handler.reset();
        PagoPluxTestSettings.clear(settings, rootId);
        superuser("DELETE FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'");
    }

    private Intent insert(String status, Instant expires, String tx) {
        Instant created = now.minus(Duration.ofHours(3));
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), null, "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", "hash-" + UUID.randomUUID(), status,
                tx, null, expires, null, null, created, created, null);
        intents.insert(i);
        return i;
    }

    private String status(Intent i) { return intents.byId(i.id()).orElseThrow().status(); }

    @Test
    void expiryJobExpiresOnlyPendingPastTtl() {
        Instant past = now.minus(Duration.ofMinutes(1));
        Intent overdue = insert("PENDING", past, null);
        Intent open = insert("PENDING", now.plus(Duration.ofHours(1)), null);
        Intent claimed = insert("CLAIMED", past, TX_PREFIX + UUID.randomUUID());
        Intent review = insert("REVIEW", past, TX_PREFIX + UUID.randomUUID());

        job.run();

        assertThat(status(overdue)).isEqualTo("EXPIRED");
        assertThat(status(open)).isEqualTo("PENDING");
        assertThat(status(claimed)).isEqualTo("CLAIMED");   // reclamado: espera su aviso
        assertThat(status(review)).isEqualTo("REVIEW");
    }

    @Test
    void theJobAlsoRetriesStuckSettlements() {
        String tx = TX_PREFIX + UUID.randomUUID();
        Intent stuck = insert("SETTLING", now.plus(Duration.ofHours(1)), tx);   // created_at = updated_at hace 3 h
        events.insertIfAbsent(new PagoPluxEventStore.Event(UUID.randomUUID(), tx, "PAGADO", 700, null, null, null, null, "v", now.minus(Duration.ofHours(1)),
                now.minus(Duration.ofHours(1)), stuck.id(), null, null));

        job.run();

        assertThat(status(stuck)).isEqualTo("PAID");
        assertThat(handler.fulfilled()).extracting(p -> p.transactionId()).containsExactly(tx);
    }

    @Test
    void doesNothingWhileAnotherReplicaHoldsTheLock() throws Exception {
        Intent overdue = insert("PENDING", now.minus(Duration.ofMinutes(1)), null);

        try (Connection other = dataSource.getConnection()) {
            assertThat(lock(other, "pg_try_advisory_lock")).isTrue();
            try {
                job.run();
                assertThat(status(overdue)).isEqualTo("PENDING");
            } finally {
                lock(other, "pg_advisory_unlock");
            }
        }

        job.run();
        assertThat(status(overdue)).isEqualTo("EXPIRED");
    }

    private static boolean lock(Connection c, String fn) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + fn + "(hashtextextended(?, 0))")) {
            ps.setString(1, IntentExpiryJob.LOCK_KEY);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }
}
