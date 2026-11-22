package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Class: TenantInfo
 *
 * Immutable view of an institution.
 *
 * Parameters:
 *
 *    id                - Identifier.
 *    slug              - Subdomain identifier.
 *    name              - Display name.
 *    status            - Status: PENDING, ACTIVE or SUSPENDED.
 *    defaultLocale     - Default language.
 *    supportedLocales  - Supported languages.
 *    settings          - Settings by section (password policy, lockout, grading...).
 *    primaryHostname   - Primary host; if no primary domain is marked, the slug's subdomain under the base domain.
 */
public record TenantInfo(UUID id, String slug, String name, TenantStatus status, String defaultLocale,
                         List<String> supportedLocales, Map<String, Object> settings, String primaryHostname) {
}
