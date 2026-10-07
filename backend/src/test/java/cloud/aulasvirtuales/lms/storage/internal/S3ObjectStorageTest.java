package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class S3ObjectStorageTest {

    @Test
    void publicUrlUsesEffectiveConfigWithoutBuildingS3Clients() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("http://x", "us-east-1", "b", "k", "", true, "https://cdn.example.com", 1L, true));
        S3Clients clients = mock(S3Clients.class);

        assertThat(new S3ObjectStorage(clients, config).publicUrl("k")).isEqualTo("https://cdn.example.com/k");
        verifyNoInteractions(clients);
    }
}
