package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }
    public record LoginRequest(@NotBlank(message = "{validation.required}") @Size(max = 254, message = "{validation.size}") String login,
                               @NotBlank(message = "{validation.required}") @Size(max = 128, message = "{validation.size}") String password) { }
    public record RefreshRequest(@NotBlank(message = "{validation.required}") String refreshToken) { }
    public record TokenResponse(String accessToken, String refreshToken, String tokenType, long expiresIn) { }
    public record MeResponse(String id, String kind, String email, String displayName, String locale, String timezone, List<String> roles,
                             List<String> capabilities,
                             /**
                              * Derecho de la institución (plan, tope de usuarios, IA); {@code null} para cuentas de plataforma o si no se pudo calcular.
                              * {@code usedUsers} sale de la caché de 30 s del derecho y puede ir hasta 30 s por detrás.
                              */
                             Entitlement entitlement,
                             /**
                              * Cédula o documento del propio usuario (spec frente C §9: la ve en su perfil, sin editarla); {@code null} si no
                              * tiene o si es una cuenta de plataforma.
                              */
                             String nationalId) { }
}
