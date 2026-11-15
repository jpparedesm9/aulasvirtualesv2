package cloud.aulasvirtuales.lms.access;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Permissions {
    boolean has(UUID userId, String capability);
    boolean has(UUID userId, String capability, long nodeId);
    long systemNodeId();
    void initializeTenant(UUID tenantId, UUID adminUserId);
    List<RoleView> roles();
    Optional<RoleView> role(String code);
    /** Roles asignables al matricular (arquetipos EDITING_TEACHER, TEACHER y STUDENT). */
    List<RoleView> courseRoles();
    List<String> rolesOf(UUID userId);
    /** Capabilities efectivas del usuario en el nodo raíz del tenant (nearest-wins, PROHIBIT absoluto). */
    List<String> capabilitiesOf(UUID userId);
    void assignRoles(UUID userId, List<String> roleCodes);
    /** Usuarios del tenant actual con una asignación (de cualquier origen) del rol dado. */
    List<UUID> usersWithRole(String roleCode);
    /**
     * Usuarios del tenant actual que tienen {@code capability} en el nodo raíz (lo que comprueba {@code @perm.has(...)}), sea cual sea el
     * rol que la conceda; respeta PROHIBIT. Solo cuenta a quien tiene alguna asignación en la raíz (no el rol implícito «Usuario»).
     */
    List<UUID> usersWithCapability(String capability);

    // ---- árbol de contextos (categorías, cursos)
    /** Crea un nodo hijo de {@code parentNodeId} y devuelve su id. */
    long createNode(short level, UUID refId, long parentNodeId);
    /** Reubica el nodo (y su subárbol) bajo otro padre. 409 si el destino es el propio nodo o un descendiente. */
    void moveNode(long nodeId, long newParentNodeId);
    /** Borra el nodo y su subárbol, con sus asignaciones y permisos. */
    void deleteNode(long nodeId);

    // ---- asignaciones con «dueño» (source_type/source_id), como component/itemid de role_assignments en Moodle
    void assignRole(UUID userId, String roleCode, long nodeId, String sourceType, String sourceId);
    /** Quita todos los roles que el origen dado concedió al usuario en el nodo. */
    void unassignRole(UUID userId, long nodeId, String sourceType, String sourceId);
    /** Roles (códigos) que el usuario tiene asignados directamente en el nodo, de cualquier origen. */
    List<String> rolesAt(UUID userId, long nodeId);

    /**
     * Concede, en el nodo raíz de la institución actual, a cada rol los permisos por defecto de su arquetipo que no tenga en ese nodo
     * (MANAGER: todos; EDITING_TEACHER, TEACHER, STUDENT y AUTHENTICATED: los de «Profesor», «Profesor sin edición», «Estudiante» y
     * «Usuario»). No toca lo que ya hay (tampoco un PROHIBIT). Pensado para después de restaurar un respaldo hecho antes de que existieran
     * esos permisos. Devuelve lo concedido como «código-de-rol capability»; vacía la caché de decisiones al confirmar.
     */
    List<String> grantMissingArchetypeDefaults();

    /** Vacía la caché de decisiones (tras operaciones masivas como una restauración). */
    void invalidateCaches();
}
