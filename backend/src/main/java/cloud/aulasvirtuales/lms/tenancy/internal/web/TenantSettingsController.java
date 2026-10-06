package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.internal.TenantAdminService;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/settings")
@PreAuthorize("@perm.has('tenant:settings:manage')")
public class TenantSettingsController {

    public record UpdateSettings(String name, String defaultLocale, List<String> supportedLocales, Map<String, Object> settings) { }

    private final TenantLookup lookup;
    private final TenantAdminService admin;

    public TenantSettingsController(TenantLookup lookup, TenantAdminService admin) {
        this.lookup = lookup;
        this.admin = admin;
    }

    @GetMapping
    public TenantInfo get() { return lookup.require(); }

    @PutMapping
    public TenantInfo update(@RequestBody UpdateSettings body) {
        return admin.updateSettings(body.name(), body.defaultLocale(), body.supportedLocales(), body.settings());
    }
}
