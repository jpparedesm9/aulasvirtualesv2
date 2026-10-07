package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.internal.BucketCorsPreparer;
import cloud.aulasvirtuales.lms.storage.internal.S3Clients;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.storage.internal.StorageConnectionTester;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageUpdate;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageView;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@RestController
@RequestMapping("/api/platform/settings/storage")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformStorageController {

    private final PlatformSettings settings;
    private final StorageConfigProvider config;
    private final StorageConnectionTester tester;
    private final BucketCorsPreparer cors;
    private final S3Clients clients;
    private final String baseDomain;

    public PlatformStorageController(PlatformSettings settings, StorageConfigProvider config, StorageConnectionTester tester,
                                     BucketCorsPreparer cors, S3Clients clients, @Value("${app.tenancy.base-domain}") String baseDomain) {
        this.settings = settings;
        this.config = config;
        this.tester = tester;
        this.cors = cors;
        this.clients = clients;
        this.baseDomain = baseDomain;
    }

    @GetMapping
    public StorageView get() {
        return new StorageView(settings.view(SettingKeys.STORAGE), config.current().isConfigured());
    }

    @PutMapping
    public StorageView update(@Valid @RequestBody StorageUpdate body) {
        settings.update(actor(), body.toValues());
        return get();
    }

    @PostMapping("/test")
    public StorageConnectionTester.TestResult test(@Valid @RequestBody(required = false) StorageUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        StorageProperties proposed = body == null ? config.current() : body.applyTo(config.current());
        StorageConnectionTester.TestResult r = tester.test(proposed);
        settings.recordAudit(actor(), "storage.test", null, "ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs());
        return r;
    }

    @PostMapping("/prepare")
    public Map<String, String> prepare() {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            String mode = cors.prepare(h.s3(), h.props().bucket(), baseDomain);
            settings.recordAudit(actor(), "storage.prepare_bucket", null, "cors=" + mode);
            return Map.of("cors", mode);
        } catch (SdkException e) {
            String reason = e instanceof S3Exception s3 ? "http=" + s3.statusCode() : e.getClass().getSimpleName();
            settings.recordAudit(actor(), "storage.prepare_bucket", null, "failed " + reason);
            throw new DomainException(ErrorCode.VALIDATION, "No se pudo configurar CORS en el proveedor (" + reason + ")");
        }
    }

    /** Valor exacto de STORAGE_ORIGINS que debe llevar el Worker público (su CSP no se actualiza sola). */
    @GetMapping("/origins")
    public Map<String, String> origins() {
        StorageProperties p = config.current();
        Set<String> origins = new LinkedHashSet<>();
        addOrigin(origins, p.endpoint());
        addOrigin(origins, p.publicBaseUrl());
        return Map.of("storageOrigins", String.join(" ", origins));
    }

    private static void addOrigin(Set<String> out, String url) {
        if (url == null || url.isBlank()) return;
        URI u = URI.create(url);
        if (u.getScheme() == null || u.getHost() == null) return;
        out.add(u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort()));
    }

    private static UUID actor() {
        return AuthenticatedPrincipal.current().userId();
    }
}
