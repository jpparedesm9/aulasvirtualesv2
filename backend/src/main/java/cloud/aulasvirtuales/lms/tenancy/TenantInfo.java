package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record TenantInfo(UUID id, String slug, String name, TenantStatus status, String defaultLocale,
                         List<String> supportedLocales, Map<String, Object> settings, String primaryHostname) {
}
