package cloud.aulasvirtuales.lms.ai.internal.usage;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecord.Outcome;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class AiCallRecorderTest extends AbstractIntegrationTest {

    @Autowired AiCallRecorder recorder;
    @Autowired AiUsageQueries usage;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clean() { recorder.flush(); jdbc.update("DELETE FROM ai_call"); }

    static AiCallRecord rec(UUID tenant, String model, Outcome outcome, boolean fallback, int latency) {
        return new AiCallRecord(tenant, AiSlot.STUDENT, AiProvider.DEEPINFRA, model, fallback, outcome == Outcome.CACHE, 100, 50, 20,
                latency, 5, outcome, new BigDecimal("0.000123"));
    }

    @Test
    void batchesRowsAndAggregatesByModelAndTenant() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        recorder.record(rec(a, "m1", Outcome.OK, false, 100));
        recorder.record(rec(a, "m1", Outcome.OK, true, 300));
        recorder.record(rec(b, "m1", Outcome.CACHE, false, 1));
        recorder.record(rec(b, "m2", Outcome.ERROR, false, 50));
        recorder.flush();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT sum(cost_usd) FROM ai_call", BigDecimal.class)).isEqualByComparingTo("0.000492");

        var byModel = usage.byModel(30);
        assertThat(byModel).hasSize(2);
        var m1 = byModel.stream().filter(m -> m.modelId().equals("m1")).findFirst().orElseThrow();
        assertThat(m1.calls()).isEqualTo(3);
        assertThat(m1.fallbackCalls()).isEqualTo(1);
        assertThat(m1.cacheCalls()).isEqualTo(1);
        assertThat(m1.errorCalls()).isZero();
        assertThat(m1.p95LatencyMs()).isGreaterThanOrEqualTo(100);
        var top = usage.topTenants(30, 10);
        assertThat(top).hasSize(2);
        assertThat(top.get(0).costUsd()).isEqualByComparingTo(top.get(1).costUsd());
    }

    @Test
    void errorAndSpilloverCountersIgnoreBusyAndCircuitOpenRows() {
        UUID t = UUID.randomUUID();
        recorder.record(rec(t, "mx", Outcome.OK, false, 10));
        recorder.record(rec(t, "mx", Outcome.OK, true, 10));        // desborde real
        recorder.record(rec(t, "mx", Outcome.BUSY, true, 0));       // saturado: no es error ni desborde
        recorder.record(rec(t, "mx", Outcome.BUSY, false, 0));
        recorder.record(rec(t, "mx", Outcome.CIRCUIT_OPEN, true, 0));
        recorder.record(rec(t, "mx", Outcome.ERROR, true, 10));     // intento fallido en respaldo: error, no desborde servido
        recorder.record(rec(t, "mx", Outcome.ERROR, false, 10));
        recorder.record(rec(t, "mx", Outcome.CACHE, false, 1));
        recorder.flush();
        var mx = usage.byModel(30).stream().filter(m -> m.modelId().equals("mx")).findFirst().orElseThrow();
        assertThat(mx.calls()).isEqualTo(8);
        assertThat(mx.errorCalls()).isEqualTo(2);
        assertThat(mx.fallbackCalls()).isEqualTo(1);
    }

    @Test
    void neverThrowsFromRecordAndAccountsForEveryRow() {
        long droppedBefore = recorder.dropped();
        for (int i = 0; i < 20_000; i++) recorder.record(rec(UUID.randomUUID(), "m", Outcome.OK, false, 1));
        recorder.flush();
        long inserted = jdbc.queryForObject("SELECT count(*) FROM ai_call", Long.class);
        // Lo que no cupo en la cola se descartó; lo que cupo se insertó: nada se pierde sin contarse.
        assertThat(inserted + (recorder.dropped() - droppedBefore)).isEqualTo(20_000);
        assertThat(inserted).isLessThanOrEqualTo(20_000);
    }

    @Test
    void failedInsertCountsRowsAsDroppedAndDoesNotThrow() {
        long droppedBefore = recorder.dropped();
        // cost_usd numeric(12,6) no admite 10^10: la base de datos rechaza el lote.
        var poison = new AiCallRecord(UUID.randomUUID(), AiSlot.STUDENT, AiProvider.DEEPINFRA, "m", false, false, 1, 1, 0, 1, 1,
                Outcome.OK, new BigDecimal("10000000000"));
        recorder.record(poison);
        recorder.record(poison);
        recorder.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call", Integer.class)).isZero();
        assertThat(recorder.dropped() - droppedBefore).isEqualTo(2);

        // Una fila inservible en el cliente (slot nulo) tampoco escapa de flush() ni se pierde sin contarse.
        recorder.record(new AiCallRecord(UUID.randomUUID(), null, AiProvider.DEEPINFRA, "m", false, false, 1, 1, 0, 1, 1,
                Outcome.OK, BigDecimal.ZERO));
        recorder.flush();
        assertThat(recorder.dropped() - droppedBefore).isEqualTo(3);

        // La cola sigue sana: el siguiente lote se guarda.
        recorder.record(rec(UUID.randomUUID(), "m", Outcome.OK, false, 1));
        recorder.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call", Integer.class)).isEqualTo(1);
    }

    @Test
    void recordNullIsANoOp() {
        long droppedBefore = recorder.dropped();
        recorder.record(null);
        recorder.flush();
        assertThat(recorder.dropped()).isEqualTo(droppedBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call", Integer.class)).isZero();
    }
}
