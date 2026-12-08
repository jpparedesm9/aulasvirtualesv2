package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class S3ClientsTest {

    static StorageProperties props(String bucket) {
        return new StorageProperties("https://s3.example.invalid", "us-east-1", bucket, "test-key", "test-secret", true, "", 1L, true);
    }

    @Test
    void sameConfigReusesTheHolderAndAChangeBuildsANewOneWithDeferredClose() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        ScheduledExecutorService closer = mock(ScheduledExecutorService.class);
        when(config.current()).thenReturn(props("a"));
        S3Clients clients = new S3Clients(config, closer, Duration.ofSeconds(60));

        S3Clients.Holder first = clients.holder();
        assertThat(clients.holder()).isSameAs(first);

        when(config.current()).thenReturn(props("b"));
        S3Clients.Holder second = clients.holder();
        assertThat(second).isNotSameAs(first);
        assertThat(second.props().bucket()).isEqualTo("b");
        verify(closer).schedule(any(Runnable.class), eq(60_000L), eq(TimeUnit.MILLISECONDS));
    }

    @Test
    void requireConfiguredFailsWhenNothingIsConfigured() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 1L, true));
        S3Clients clients = new S3Clients(config, mock(ScheduledExecutorService.class), Duration.ofSeconds(60));

        assertThatThrownBy(clients::requireConfigured).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code().name()).isEqualTo("STORAGE_NOT_CONFIGURED");
    }

    @Test
    void keysWithoutAnEndpointAreNotConfiguredAndBuildNoClient() {
        StorageProperties keysOnly = new StorageProperties(" ", "us-east-1", "b", "test-key", "test-secret", true, "", 1L, true);
        assertThat(keysOnly.isConfigured()).isFalse();
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(keysOnly);
        S3Clients clients = new S3Clients(config, mock(ScheduledExecutorService.class), Duration.ofSeconds(60));

        assertThatThrownBy(clients::requireConfigured).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code().name()).isEqualTo("STORAGE_NOT_CONFIGURED");
        // never the SDK's default AWS endpoint: no client is built without an explicit endpoint
        assertThatThrownBy(() -> S3Clients.build(keysOnly)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void halfConfiguredCredentialsMapToStorageNotConfigured() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("https://s3.example.invalid", "us-east-1", "b", "test-key", "", true, "", 1L, true));
        S3Clients clients = new S3Clients(config, mock(ScheduledExecutorService.class), Duration.ofSeconds(60));

        assertThatThrownBy(clients::holder).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code().name()).isEqualTo("STORAGE_NOT_CONFIGURED");
        assertThatThrownBy(clients::requireConfigured).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code().name()).isEqualTo("STORAGE_NOT_CONFIGURED");
    }
}
