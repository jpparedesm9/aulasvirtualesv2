package cloud.aulasvirtuales.lms.tenancy;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Class: TenantRegistration
 *
 * Solicitud de registro de una institución (alta pública). El {@code toString} oculta la contraseña y el cupón.
 *
 * Parameters:
 *
 *    institutionName  - Nombre de la institución.
 *    slug             - Identificador para el subdominio; lo valida {@code SlugPolicy}.
 *    customDomain     - Dominio propio opcional; queda PENDING hasta verificarlo por DNS.
 *    adminEmail       - Correo del primer administrador.
 *    adminPassword    - Contraseña del primer administrador.
 *    adminDisplayName - Nombre visible del administrador.
 *    locale           - Idioma ({@code es} o {@code en}); nulo equivale a {@code es}.
 *    couponCode       - Cupón de invitación opcional (ADR-0102).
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
     *    El idioma indicado o {@code es} si es nulo.
     */
    public String localeOrDefault() { return locale == null ? "es" : locale; }
    /**
     * Function: TenantRegistration
     *
     * Registro sin cupón (los campos obligatorios en orden).
     */
    public TenantRegistration(String institutionName, String slug, String customDomain, String adminEmail, String adminPassword, String adminDisplayName, String locale) {
        this(institutionName, slug, customDomain, adminEmail, adminPassword, adminDisplayName, locale, null);
    }
}
