package cloud.aulasvirtuales.lms.identity.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.PreparedPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UserCreated;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.web.PageRequests;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/users")
public class TenantUserController {

    private static final String ADMIN_ROLE = "admin";

    public record CreateUser(@NotBlank(message = "{validation.required}") @Pattern(regexp = "^[a-z0-9._-]{3,64}$") String username,
                             @NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String email,
                             @NotBlank(message = "{validation.required}") String displayName,
                             @NotBlank(message = "{validation.required}") String password,
                             @Pattern(regexp = "es|en") String locale,
                             Boolean sendWelcome) { }
    public record PatchUser(String displayName, @Pattern(regexp = "es|en") String locale, String timezone,
                            UserAccount.UserStatusView status,
                            @Size(max = 30) String nationalId) { }
    public record SetRoles(List<String> roles) { }
    public record UserWithRoles(UserAccount user, List<String> roles) { }

    private final UserAccounts accounts;
    private final Permissions permissions;
    private final ApplicationEventPublisher events;

    public TenantUserController(UserAccounts accounts, Permissions permissions, ApplicationEventPublisher events) {
        this.accounts = accounts;
        this.permissions = permissions;
        this.events = events;
    }

    @GetMapping
    @PreAuthorize("@perm.has('users:view')")
    public PageResponse<UserAccount> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                                          @RequestParam(required = false) String query,
                                          @RequestParam(defaultValue = "false") boolean neverLoggedIn) {
        if (neverLoggedIn) {
            return PageResponse.of(accounts.neverLoggedIn(query, PageRequests.of(page, size, Sort.by("displayName"))));
        }
        if (query != null && !query.isBlank()) {
            return PageResponse.of(accounts.search(query, PageRequests.of(page, size, Sort.by("displayName"))));
        }
        return PageResponse.of(accounts.list(PageRequests.of(page, size, Sort.by("createdAt").descending())));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@perm.has('users:manage')")
    public UserWithRoles create(@Valid @RequestBody CreateUser body) {
        // el hash (Argon2, caro a propósito) antes de abrir la transacción del alta: no retiene una conexión mientras se calcula
        PreparedPassword password = accounts.preparePassword(body.password());
        UserAccount u = accounts.create(new NewUser(body.username(), body.email(), body.displayName(), null,
                body.locale() == null ? "es" : body.locale()), password);
        // la cuenta ya está confirmada: el correo de bienvenida (por defecto sí) no puede deshacer el alta
        events.publishEvent(new UserCreated(u.id(), !Boolean.FALSE.equals(body.sendWelcome())));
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
        if (body.status() != null) {
            UserAccount current = accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (current.status() != body.status()) {
                if (id.equals(AuthenticatedPrincipal.current().userId())) throw new DomainException(ErrorCode.CONFLICT);   // no se puede desactivar a sí mismo
                if (body.status() != UserAccount.UserStatusView.ACTIVE) requireAnotherActiveAdminIfAdmin(id);
            }
        }
        return accounts.update(id, body.displayName(), body.locale(), body.timezone(), body.status(), body.nationalId());
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("@perm.has('roles:manage')")
    public Map<String, List<String>> setRoles(@PathVariable UUID id, @RequestBody SetRoles body) {
        accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        List<String> wanted = body.roles() == null ? List.of() : body.roles();
        if (!wanted.contains(ADMIN_ROLE)) requireAnotherActiveAdminIfAdmin(id);   // quitar admin: no puede ser el último
        permissions.assignRoles(id, wanted);
        return Map.of("roles", permissions.rolesOf(id));
    }

    /** Si el usuario es administrador, debe existir otro administrador activo; si no, 409 (el tenant quedaría sin administración). */
    private void requireAnotherActiveAdminIfAdmin(UUID userId) {
        List<UUID> admins = permissions.usersWithRole(ADMIN_ROLE);
        if (!admins.contains(userId)) return;
        boolean another = admins.stream().filter(a -> !a.equals(userId))
                .anyMatch(a -> accounts.findById(a).map(u -> u.status() == UserAccount.UserStatusView.ACTIVE).orElse(false));
        if (!another) throw new DomainException(ErrorCode.CONFLICT);
    }
}
