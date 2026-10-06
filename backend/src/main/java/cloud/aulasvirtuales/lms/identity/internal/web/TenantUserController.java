package cloud.aulasvirtuales.lms.identity.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/users")
public class TenantUserController {

    public record CreateUser(@NotBlank(message = "{validation.required}") @Pattern(regexp = "^[a-z0-9._-]{3,64}$") String username,
                             @NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String email,
                             @NotBlank(message = "{validation.required}") String displayName,
                             @NotBlank(message = "{validation.required}") String password,
                             @Pattern(regexp = "es|en") String locale) { }
    public record PatchUser(String displayName, @Pattern(regexp = "es|en") String locale, String timezone,
                            UserAccount.UserStatusView status) { }
    public record SetRoles(List<String> roles) { }
    public record UserWithRoles(UserAccount user, List<String> roles) { }

    private final UserAccounts accounts;
    private final Permissions permissions;

    public TenantUserController(UserAccounts accounts, Permissions permissions) {
        this.accounts = accounts;
        this.permissions = permissions;
    }

    @GetMapping
    @PreAuthorize("@perm.has('users:view')")
    public PageResponse<UserAccount> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(accounts.list(PageRequest.of(page, Math.min(size, 200), Sort.by("createdAt").descending())));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@perm.has('users:manage')")
    public UserWithRoles create(@Valid @RequestBody CreateUser body) {
        UserAccount u = accounts.create(new NewUser(body.username(), body.email(), body.displayName(), body.password(),
                body.locale() == null ? "es" : body.locale()));
        return new UserWithRoles(u, permissions.rolesOf(u.id()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('users:view')")
    public UserWithRoles get(@PathVariable UUID id) {
        UserAccount u = accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new UserWithRoles(u, permissions.rolesOf(id));
    }

    @PatchMapping("/{id}")
    @PreAuthorize("@perm.has('users:manage')")
    public UserAccount patch(@PathVariable UUID id, @Valid @RequestBody PatchUser body) {
        return accounts.update(id, body.displayName(), body.locale(), body.timezone(), body.status());
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("@perm.has('roles:manage')")
    public Map<String, List<String>> setRoles(@PathVariable UUID id, @RequestBody SetRoles body) {
        accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        permissions.assignRoles(id, body.roles() == null ? List.of() : body.roles());
        return Map.of("roles", permissions.rolesOf(id));
    }
}
