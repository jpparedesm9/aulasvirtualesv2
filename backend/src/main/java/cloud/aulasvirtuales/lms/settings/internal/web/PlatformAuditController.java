package cloud.aulasvirtuales.lms.settings.internal.web;

import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/platform/audit")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformAuditController {

    private final PlatformSettings settings;

    public PlatformAuditController(PlatformSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    public List<AuditEntry> list(@RequestParam(defaultValue = "50") int limit) {
        return settings.recentAudit(limit);
    }
}
