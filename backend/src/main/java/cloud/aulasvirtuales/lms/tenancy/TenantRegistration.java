package cloud.aulasvirtuales.lms.tenancy;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record TenantRegistration(
        @NotBlank(message = "{validation.required}") @Size(max = 200) String institutionName,
        @NotBlank(message = "{validation.required}") @Size(max = 63) String slug,
        @Size(max = 253) String customDomain,
        @NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") @Size(max = 254) String adminEmail,
        @NotBlank(message = "{validation.required}") @Size(max = 128) String adminPassword,
        @NotBlank(message = "{validation.required}") @Size(max = 200) String adminDisplayName,
        @Pattern(regexp = "es|en") String locale) {
    @Override
    public String toString() {
        return "TenantRegistration[institutionName=" + institutionName + ", slug=" + slug + ", customDomain=" + customDomain
                + ", adminEmail=" + adminEmail + ", adminPassword=***, adminDisplayName=" + adminDisplayName
                + ", locale=" + locale + "]";
    }

    public String localeOrDefault() { return locale == null ? "es" : locale; }
}
