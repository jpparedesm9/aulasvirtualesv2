package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.storage.Storage;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** {@link Storage} sobre los clientes S3 reconstruibles y {@link BucketCorsPreparer}. */
@Component
public class StorageService implements Storage {

    private final StorageConfigProvider config;
    private final S3Clients clients;
    private final BucketCorsPreparer cors;
    private final String baseDomain;

    public StorageService(StorageConfigProvider config, S3Clients clients, BucketCorsPreparer cors,
                          @Value("${app.tenancy.base-domain}") String baseDomain) {
        this.config = config;
        this.clients = clients;
        this.cors = cors;
        this.baseDomain = baseDomain;
    }

    @Override
    public boolean isConfigured() {
        return config.current().isConfigured();
    }

    /** Sin almacenamiento configurado → {@code STORAGE_NOT_CONFIGURED}; los errores del proveedor ({@code SdkException}) se propagan. */
    @Override
    public String prepareBucketCors(List<String> extraOrigins) {
        S3Clients.Holder h = clients.requireConfigured();
        return cors.prepare(h.s3(), h.props().bucket(), baseDomain, extraOrigins);
    }

    @Override
    public String bucketCorsRuleJson(List<String> extraOrigins) {
        return BucketCorsPreparer.ruleJson(baseDomain, extraOrigins);
    }
}
