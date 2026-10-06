package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public")
public class PublicTenantController {

    private final TenantLookup tenants;

    public PublicTenantController(TenantLookup tenants) {
        this.tenants = tenants;
    }

    @GetMapping("/tenant")
    public Map<String, Object> tenant() {
        TenantInfo t = tenants.require();
        return Map.of("id", t.id(), "slug", t.slug(), "name", t.name(), "status", t.status().name(),
                "defaultLocale", t.defaultLocale(), "supportedLocales", t.supportedLocales(),
                "primaryHostname", t.primaryHostname());
    }
}
