package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.Outcome;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.ProbeResult;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.StepResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Class: ExternalStorageProbeTest
 *
 * Runs the capability probe against a real bucket, on demand ({@code make storage-contract}), with the same
 * {@code STORAGE_CONTRACT_*} variables and the same enabling condition (endpoint and both keys) as
 * {@link ExternalObjectStorageContractTest}. Conditional PUT is reported, not required:
 * the step-by-step result is printed to the test log.
 */
@EnabledIfEnvironmentVariable(named = "STORAGE_CONTRACT_ENDPOINT", matches = ".+")
@EnabledIfEnvironmentVariable(named = "STORAGE_CONTRACT_ACCESS_KEY", matches = ".*\\S.*")
@EnabledIfEnvironmentVariable(named = "STORAGE_CONTRACT_SECRET_KEY", matches = ".*\\S.*")
class ExternalStorageProbeTest {

    @Test
    void everyRequiredStepPassesOnTheExternalBucket() {
        ProbeResult r = new StorageProbe().probe(new ExternalObjectStorageContractTest().props());
        r.steps().forEach(s -> System.out.printf("probe external: %-16s %-11s %5d ms %s%n", s.step(), s.outcome(), s.elapsedMs(),
                s.message() == null ? "" : s.message()));
        System.out.printf("probe external: ok=%s conditionalPut=%s total=%d ms%n", r.ok(), r.conditionalPut(), r.elapsedMs());

        assertThat(r.ok()).isTrue();
        assertThat(r.steps()).extracting(StepResult::step)
                .containsExactly("roundtrip", "range", "list-delete", "multipart", "presigned", "conditional-put", "copy", "cors");
        assertThat(r.steps()).filteredOn(StepResult::required).allMatch(s -> s.outcome() == Outcome.OK);
    }
}
