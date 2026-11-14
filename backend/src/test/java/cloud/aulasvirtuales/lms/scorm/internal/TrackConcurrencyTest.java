package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Dos pestañas o dos dispositivos guardan a la vez con el mismo {@code seq} (Review Focus 4): gana uno, el otro recibe 409. */
class TrackConcurrencyTest extends ScormFixtures {

    @Test
    void concurrentCommitsWithTheSameSeqOneWins() throws Exception {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        var launch = launched(student, item);
        String attempt = TenantApi.json(launch, "$.attemptId");
        String sco = TenantApi.json(launch, "$.startScoId");

        for (int round = 1; round <= 3; round++) {
            int seq = round;
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            List<Integer> statuses = new ArrayList<>();
            try {
                List<Future<MvcTestResult>> futures = new ArrayList<>();
                for (String location : List.of("a" + seq, "b" + seq)) {
                    futures.add(pool.submit(() -> {
                        go.await();
                        return commit(student, item, attempt, sco, seq, "{\"cmi.core.lesson_location\":\"%s\"}".formatted(location), false);
                    }));
                }
                go.countDown();
                for (Future<MvcTestResult> f : futures) {
                    MvcTestResult r = f.get();
                    statuses.add(r.getResponse().getStatus());
                    if (r.getResponse().getStatus() == 409) {
                        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("SCORM_STALE_COMMIT");
                        assertThat(TenantApi.<Integer>json(r, "$.seq")).isEqualTo(seq);
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            assertThat(statuses).as("ronda " + round).containsExactlyInAnyOrder(200, 409);
            assertThat(tenantQuery(Integer.class, "SELECT seq FROM scorm_track WHERE attempt_id = ?::uuid", attempt)).isEqualTo(seq);
        }
        assertThat(rows("SELECT count(*) FROM scorm_track WHERE attempt_id = ?::uuid", attempt)).isEqualTo(1);
    }
}
