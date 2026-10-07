package cloud.aulasvirtuales.lms.auth.internal.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }
    public record LoginRequest(@NotBlank(message = "{validation.required}") @Size(max = 254, message = "{validation.size}") String login,
                               @NotBlank(message = "{validation.required}") @Size(max = 128, message = "{validation.size}") String password) { }
    public record RefreshRequest(@NotBlank(message = "{validation.required}") String refreshToken) { }
    public record TokenResponse(String accessToken, String refreshToken, String tokenType, long expiresIn) { }
    public record MeResponse(String id, String kind, String email, String displayName, String locale, List<String> roles,
                             List<String> capabilities) { }
}
