package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class StorageConnectionTesterTest extends AbstractIntegrationTest {

    @Autowired StorageConnectionTester tester;
    @Autowired StorageConfigProvider config;

    private StorageProperties withSecret(String secret) {
        StorageProperties p = config.current();
        return new StorageProperties(p.endpoint(), p.region(), p.bucket(), p.accessKey(), secret, p.pathStyle(), p.publicBaseUrl(), p.maxUploadBytes(), p.conditionalPut());
    }

    @Test
    void roundTripSucceedsAgainstTheConfiguredStore() {
        StorageConnectionTester.TestResult r = tester.test(config.current());
        assertThat(r.ok()).as(r.message()).isTrue();
        assertThat(r.step()).isEqualTo("done");
    }

    @Test
    void wrongSecretFailsAtPutWithoutLeakingIt() {
        StorageConnectionTester.TestResult r = tester.test(withSecret("wrong-secret-value"));
        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("put");
        assertThat(r.message()).doesNotContain("wrong-secret-value").doesNotContain(config.current().secretKey());
    }

    @Test
    void unreachableEndpointFailsCleanly() {
        StorageProperties p = config.current();
        StorageProperties dead = new StorageProperties("http://localhost:1", p.region(), p.bucket(), p.accessKey(), p.secretKey(), true, "", 1L, true);
        StorageConnectionTester.TestResult r = tester.test(dead);
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).doesNotContain(p.secretKey());
    }

    @Test
    void notConfiguredStoreIsReportedWithoutTryingToConnect() {
        StorageProperties none = new StorageProperties("", "auto", "b", "", "", true, "", 1L, true);
        StorageConnectionTester.TestResult r = tester.test(none);
        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("connect");
    }
}
