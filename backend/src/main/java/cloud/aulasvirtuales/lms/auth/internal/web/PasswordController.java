package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.PasswordResetService;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class PasswordController {

    public record ResetRequest(@NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String email) { }
    public record ResetConfirm(@NotBlank(message = "{validation.required}") String token,
                               @NotBlank(message = "{validation.required}") String newPassword) { }
    public record ChangeRequest(@NotBlank(message = "{validation.required}") String currentPassword,
                                @NotBlank(message = "{validation.required}") String newPassword) { }

    private final PasswordResetService resets;
    private final UserAccounts accounts;

    public PasswordController(PasswordResetService resets, UserAccounts accounts) {
        this.resets = resets;
        this.accounts = accounts;
    }

    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void request(@Valid @RequestBody ResetRequest body) { resets.request(body.email()); }

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirm(@Valid @RequestBody ResetConfirm body) { resets.confirm(body.token(), body.newPassword()); }

    @PostMapping("/password/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@Valid @RequestBody ChangeRequest body) {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!accounts.verifyPassword(p.userId(), body.currentPassword())) throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        accounts.changePassword(p.userId(), body.newPassword());
    }
}
