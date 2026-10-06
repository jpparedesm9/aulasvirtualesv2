package cloud.aulasvirtuales.lms.access;

import java.util.List;
import java.util.UUID;

public interface Permissions {
    boolean has(UUID userId, String capability);
    boolean has(UUID userId, String capability, long nodeId);
    long systemNodeId();
    void initializeTenant(UUID tenantId, UUID adminUserId);
    List<RoleView> roles();
    List<String> rolesOf(UUID userId);
    void assignRoles(UUID userId, List<String> roleCodes);
    /** Usuarios del tenant actual con una asignación (de cualquier origen) del rol dado. */
    List<UUID> usersWithRole(String roleCode);
}
