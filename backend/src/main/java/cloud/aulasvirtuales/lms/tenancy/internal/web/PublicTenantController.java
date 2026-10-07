package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.StorageEndpoints;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public")
public class PublicTenantController {

    private final TenantLookup tenants;
    private final Assets assets;

    public PublicTenantController(TenantLookup tenants, Assets assets) {
        this.tenants = tenants;
        this.assets = assets;
    }

    @GetMapping("/tenant")
    public Map<String, Object> tenant() {
        TenantInfo t = tenants.require();
        StorageEndpoints ep = assets.endpoints();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", t.id());
        body.put("slug", t.slug());
        body.put("name", t.name());
        body.put("status", t.status().name());
        body.put("defaultLocale", t.defaultLocale());
        body.put("supportedLocales", t.supportedLocales());
        body.put("primaryHostname", t.primaryHostname());
        body.put("storage", Map.of("publicBaseUrl", ep.publicBaseUrl(), "uploadOrigin", ep.uploadOrigin()));
        return body;
    }
}
