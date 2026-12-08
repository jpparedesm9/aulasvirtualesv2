package cloud.aulasvirtuales.lms.storage.internal;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Class: ExternalObjectStorageContractTest
 *
 * Runs the ObjectStorage contract against a real bucket, on demand ({@code make storage-contract}). Enabled only when
 * {@code STORAGE_CONTRACT_ENDPOINT} is set; the bucket must already exist, this test never creates it.
 *
 * Environment:
 *
 *    STORAGE_CONTRACT_ENDPOINT, STORAGE_CONTRACT_REGION, STORAGE_CONTRACT_BUCKET, STORAGE_CONTRACT_ACCESS_KEY,
 *    STORAGE_CONTRACT_SECRET_KEY, STORAGE_CONTRACT_PATH_STYLE (true/false) and optionally STORAGE_CONTRACT_CONDITIONAL_PUT
 *    (default true).
 */
@EnabledIfEnvironmentVariable(named = "STORAGE_CONTRACT_ENDPOINT", matches = ".+")
class ExternalObjectStorageContractTest extends ObjectStorageContract {

    @Override
    protected StorageProperties props() {
        String conditional = System.getenv("STORAGE_CONTRACT_CONDITIONAL_PUT");
        return new StorageProperties(System.getenv("STORAGE_CONTRACT_ENDPOINT"), System.getenv("STORAGE_CONTRACT_REGION"),
                System.getenv("STORAGE_CONTRACT_BUCKET"), System.getenv("STORAGE_CONTRACT_ACCESS_KEY"),
                System.getenv("STORAGE_CONTRACT_SECRET_KEY"), Boolean.parseBoolean(System.getenv("STORAGE_CONTRACT_PATH_STYLE")), "",
                1024L * 1024 * 1024, conditional == null || conditional.isBlank() || Boolean.parseBoolean(conditional));
    }
}
