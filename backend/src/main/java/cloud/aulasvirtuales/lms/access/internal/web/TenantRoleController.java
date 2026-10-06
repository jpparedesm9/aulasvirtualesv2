package cloud.aulasvirtuales.lms.access.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tenant/roles")
public class TenantRoleController {
    private final Permissions permissions;
    public TenantRoleController(Permissions permissions) { this.permissions = permissions; }

    @GetMapping
    @PreAuthorize("@perm.has('users:view')")
    public List<RoleView> roles() { return permissions.roles(); }
}
