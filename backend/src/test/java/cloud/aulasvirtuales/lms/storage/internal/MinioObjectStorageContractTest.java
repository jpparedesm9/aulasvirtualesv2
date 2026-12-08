package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.support.MinioSupport;

/**
 * Class: MinioObjectStorageContractTest
 *
 * Runs the ObjectStorage contract against a throwaway MinIO container (needs Docker).
 */
class MinioObjectStorageContractTest extends ObjectStorageContract {

    @Override
    protected StorageProperties props() {
        return MinioSupport.start();
    }
}
