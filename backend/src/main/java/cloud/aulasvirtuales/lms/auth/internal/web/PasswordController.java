package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.PasswordResetService;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class PasswordController {

    public record ResetRequest(@NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String email) { }
    public record ResetConfirm(@NotBlank(message = "{validation.required}") @Size(max = 200, message = "{validation.size}") String token,
                               @NotBlank(message = "{validation.required}") @Size(max = 128, message = "{validation.size}") String newPassword) { }
    public record ChangeRequest(@NotBlank(message = "{validation.required}") @Size(max = 128, message = "{validation.size}") String currentPassword,
                                @NotBlank(message = "{validation.required}") @Size(max = 128, message = "{validation.size}") String newPassword) { }

    private final PasswordResetService resets;
    private final UserAccounts accounts;
    private final TokenService tokens;
    private final PlatformAccounts platformAccounts;

    public PasswordController(PasswordResetService resets, UserAccounts accounts, TokenService tokens,
                              PlatformAccounts platformAccounts) {
        this.resets = resets;
        this.accounts = accounts;
        this.tokens = tokens;
        this.platformAccounts = platformAccounts;
    }

    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void request(@Valid @RequestBody ResetRequest body) { resets.request(body.email()); }

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirm(@Valid @RequestBody ResetConfirm body) {
        UUID userId = resets.confirm(body.token(), body.newPassword());
        // tras el commit de confirm: recordSuccess abre su propia transacción con FOR UPDATE sobre app_user
        accounts.recordSuccess(userId);
    }

    @PostMapping("/password/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@Valid @RequestBody ChangeRequest body) {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() == AuthenticatedPrincipal.Kind.PLATFORM) {
            // los tokens de plataforma son sin estado y no hay refresh tokens que revocar
            platformAccounts.changePassword(p.userId(), body.currentPassword(), body.newPassword());
            return;
        }
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!accounts.verifyPassword(p.userId(), body.currentPassword())) throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        // preparada (política y hash) antes de la transacción que la guarda: el Argon2 no retiene una conexión del pool
        accounts.changePassword(p.userId(), accounts.preparePassword(body.newPassword()));
        tokens.revokeAllForUser(p.userId());
        resets.notifyPasswordChanged(p.userId());
    }
}
