package cloud.aulasvirtuales.lms.tenancy;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Class: TenantRegistration
 *
 * Registration request for an institution (public sign-up). {@code toString} hides the password and the coupon.
 *
 * Parameters:
 *
 *    institutionName  - Institution name.
 *    slug             - Identifier for the subdomain; validated by {@code SlugPolicy}.
 *    customDomain     - Optional custom domain; stays PENDING until verified through DNS.
 *    adminEmail       - Email of the first administrator.
 *    adminPassword    - Password of the first administrator.
 *    adminDisplayName - Administrator's display name.
 *    locale           - Language ({@code es} or {@code en}); null is equivalent to {@code es}.
 *    couponCode       - Optional invitation coupon (ADR-0102).
 */
public record TenantRegistration(
        @NotBlank(message = "{validation.required}") @Size(max = 200) String institutionName,
        @NotBlank(message = "{validation.required}") @Size(max = 63) String slug,
        @Size(max = 253) String customDomain,
        @NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") @Size(max = 254) String adminEmail,
        @NotBlank(message = "{validation.required}") @Size(max = 128) String adminPassword,
        @NotBlank(message = "{validation.required}") @Size(max = 200) String adminDisplayName,
        @Pattern(regexp = "es|en") String locale,
        @Size(max = 64) String couponCode) {
    @Override
    public String toString() {
        return "TenantRegistration[institutionName=" + institutionName + ", slug=" + slug + ", customDomain=" + customDomain
                + ", adminEmail=" + adminEmail + ", adminPassword=***, adminDisplayName=" + adminDisplayName
                + ", locale=" + locale + ", couponCode=" + (couponCode == null ? "null" : "***") + "]";
    }

    /**
     * Function: localeOrDefault
     *
     * Returns:
     *
     *    The given language or {@code es} if it is null.
     */
    public String localeOrDefault() { return locale == null ? "es" : locale; }
    /**
     * Function: TenantRegistration
     *
     * Registration without a coupon (the required fields in order).
     */
    public TenantRegistration(String institutionName, String slug, String customDomain, String adminEmail, String adminPassword, String adminDisplayName, String locale) {
        this(institutionName, slug, customDomain, adminEmail, adminPassword, adminDisplayName, locale, null);
    }
}
