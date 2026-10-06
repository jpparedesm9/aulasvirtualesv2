package cloud.aulasvirtuales.lms.auth.internal.web;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }
    public record LoginRequest(@NotBlank(message = "{validation.required}") String login,
                               @NotBlank(message = "{validation.required}") String password) { }
    public record RefreshRequest(@NotBlank(message = "{validation.required}") String refreshToken) { }
    public record TokenResponse(String accessToken, String refreshToken, String tokenType, long expiresIn) { }
    public record MeResponse(String id, String kind, String email, String displayName, String locale, List<String> roles) { }
}
