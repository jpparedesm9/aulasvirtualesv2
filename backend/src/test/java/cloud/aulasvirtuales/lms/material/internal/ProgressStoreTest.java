package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class ProgressStoreTest extends MaterialFlowSupport {

    @Autowired ItemProgressStore store;
    @Autowired ProgressRecorder recorder;

    @Test
    void ensureIsIdempotentAndSavePersistsAccumulatedState() {
        String s = section("S1");
        UUID item = UUID.fromString(link(s, "Lectura", "https://example.com"));
        UUID user = UUID.fromString(studentId);
        UUID course = UUID.fromString(courseId);
        Instant beat = Instant.parse("2026-10-13T10:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            store.ensure(user, item, course);
            store.ensure(user, item, course);                       // no duplica
            assertThat(store.lock(user, item).orElseThrow().watchedSeconds()).isZero();
            store.save(user, item, 20, 25, 100, null, null, beat);
            var row = store.find(user, item).orElseThrow();
            assertThat(row.watchedSeconds()).isEqualTo(20);
            assertThat(row.lastPosition()).isEqualTo(25);
            assertThat(row.durationSeconds()).isEqualTo(100);
            assertThat(row.completedAt()).isNull();
            assertThat(row.lastBeatAt()).isEqualTo(beat);
            store.markCompleted(user, item, beat, "MANUAL");
            assertThat(store.find(user, item).orElseThrow().completedBy()).isEqualTo("MANUAL");
            store.clearCompleted(user, item);
            assertThat(store.find(user, item).orElseThrow().completedAt()).isNull();
        });
    }

    @Test
    void activityParticipationCompletesTheItemAutomatically() {
        String s = section("S2");
        UUID item = UUID.fromString(link(s, "Foro", "https://example.com"));
        UUID user = UUID.fromString(studentId);
        UUID course = UUID.fromString(courseId);
        TenantContext.runAs(t.tenantId(), () -> {
            recorder.activityParticipated(user, course, item);
            var row = store.find(user, item).orElseThrow();
            assertThat(row.completedAt()).isNotNull();
            assertThat(row.completedBy()).isEqualTo("AUTO");
        });
    }
}
