package cloud.aulasvirtuales.lms.access;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Permissions
 *
 * API pública del módulo de acceso: roles, capacidades y árbol de contextos de la institución actual (cada llamada usa
 * {@code TenantContext}). El modelo imita al de Moodle: los roles se asignan en un nodo del árbol (sistema, categoría, curso) y se heredan
 * hacia abajo; para cada capacidad gana la definición de cada rol más cercana al nodo consultado, basta un ALLOW de algún rol y un PROHIBIT
 * en cualquier punto de la cadena veta siempre. Además todo usuario autenticado recibe implícitamente el rol de arquetipo AUTHENTICATED
 * («Usuario»). Los nombres de capacidad están en {@link Capabilities}; los niveles del árbol, en {@link ScopeLevels}.
 *
 * Las decisiones se cachean 60 segundos por persona, por lo que un cambio hecho en otra réplica puede tardar ese tiempo en verse.
 * Los métodos que modifican el árbol o las asignaciones descartan la caché afectada al confirmarse la transacción.
 */
public interface Permissions {

    /**
     * Function: has
     *
     * Parameters:
     *
     *    userId     - Usuario a comprobar.
     *    capability - Código de capacidad (ver {@link Capabilities}).
     *
     * Returns:
     *
     *    true si el usuario tiene la capacidad en el nodo raíz de la institución actual.
     */
    boolean has(UUID userId, String capability);

    /**
     * Function: has
     *
     * Igual que {@link #has(UUID, String)} pero en un nodo concreto del árbol (p. ej. un curso), donde cuentan también las asignaciones de
     * sus ancestros.
     *
     * Parameters:
     *
     *    userId     - Usuario a comprobar.
     *    capability - Código de capacidad.
     *    nodeId     - Nodo del árbol de contextos.
     *
     * Returns:
     *
     *    true si el usuario tiene la capacidad en ese nodo.
     */
    boolean has(UUID userId, String capability, long nodeId);

    /**
     * Function: systemNodeId
     *
     * Returns:
     *
     *    El id del nodo raíz (nivel SYSTEM) de la institución actual.
     *
     * Throws:
     *
     *    DomainException con {@code TENANT_REQUIRED} si no hay institución activa o aún no tiene nodo raíz.
     */
    long systemNodeId();

    /**
     * Function: initializeTenant
     *
     * Crea para una institución nueva su nodo raíz, los roles por defecto con sus permisos y la asignación del rol de administrador.
     *
     * Parameters:
     *
     *    tenantId    - Institución recién creada.
     *    adminUserId - Primer administrador.
     */
    void initializeTenant(UUID tenantId, UUID adminUserId);

    /**
     * Function: roles
     *
     * Returns:
     *
     *    Todos los roles de la institución actual, ordenados por su orden de presentación.
     */
    List<RoleView> roles();

    /**
     * Function: role
     *
     * Parameters:
     *
     *    code - Código del rol.
     *
     * Returns:
     *
     *    El rol con ese código, o vacío si no existe.
     */
    Optional<RoleView> role(String code);

    /**
     * Function: courseRoles
     *
     * Returns:
     *
     *    Roles asignables al matricular (arquetipos EDITING_TEACHER, TEACHER y STUDENT).
     */
    List<RoleView> courseRoles();

    /**
     * Function: rolesOf
     *
     * Parameters:
     *
     *    userId - Usuario.
     *
     * Returns:
     *
     *    Códigos de los roles que el usuario tiene asignados en algún nodo, sin repetir y ordenados. No incluye el rol implícito «Usuario».
     */
    List<String> rolesOf(UUID userId);

    /**
     * Function: capabilitiesOf
     *
     * Capabilities efectivas del usuario en el nodo raíz de la institución (nearest-wins, PROHIBIT absoluto).
     *
     * Parameters:
     *
     *    userId - Usuario.
     *
     * Returns:
     *
     *    Códigos de capacidad ordenados alfabéticamente.
     */
    List<String> capabilitiesOf(UUID userId);

    /**
     * Function: assignRoles
     *
     * Deja al usuario con exactamente estos roles manuales en el nodo raíz: añade los que falten y quita los manuales que sobren. No
     * toca las asignaciones con otro origen (p. ej. matrículas).
     *
     * Parameters:
     *
     *    userId    - Usuario.
     *    roleCodes - Códigos de los roles deseados.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si algún código no existe.
     */
    void assignRoles(UUID userId, List<String> roleCodes);

    /**
     * Function: usersWithRole
     *
     * Usuarios de la institución actual con una asignación (de cualquier origen) del rol dado.
     *
     * Parameters:
     *
     *    roleCode - Código del rol.
     *
     * Returns:
     *
     *    Identificadores de usuario.
     */
    List<UUID> usersWithRole(String roleCode);

    /**
     * Function: usersWithCapability
     *
     * Usuarios de la institución actual que tienen {@code capability} en el nodo raíz (lo que comprueba {@code @perm.has(...)}), sea cual sea el
     * rol que la conceda; respeta PROHIBIT. Solo cuenta a quien tiene alguna asignación en la raíz (no el rol implícito «Usuario»).
     *
     * Parameters:
     *
     *    capability - Código de capacidad.
     *
     * Returns:
     *
     *    Identificadores de usuario.
     */
    List<UUID> usersWithCapability(String capability);

    // ---- árbol de contextos (categorías, cursos)
    /**
     * Function: createNode
     *
     * Crea un nodo hijo de {@code parentNodeId} y devuelve su id.
     *
     * Parameters:
     *
     *    level        - Nivel del nodo (ver {@link ScopeLevels}).
     *    refId        - Identificador de la entidad que representa (categoría, curso).
     *    parentNodeId - Nodo padre.
     *
     * Returns:
     *
     *    El id del nodo creado.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si el padre no existe.
     */
    long createNode(short level, UUID refId, long parentNodeId);
    /**
     * Function: moveNode
     *
     * Reubica el nodo (y su subárbol) bajo otro padre y descarta las decisiones cacheadas de la institución.
     *
     * Parameters:
     *
     *    nodeId          - Nodo a mover.
     *    newParentNodeId - Nuevo padre.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} (409) si el destino es el propio nodo o un descendiente, o {@code NOT_FOUND} si algún nodo no existe.
     */
    void moveNode(long nodeId, long newParentNodeId);
    /**
     * Function: deleteNode
     *
     * Borra el nodo y su subárbol, con sus asignaciones y permisos.
     *
     * Parameters:
     *
     *    nodeId - Nodo a borrar.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si no existe.
     */
    void deleteNode(long nodeId);

    // ---- asignaciones con «dueño» (source_type/source_id), como component/itemid de role_assignments en Moodle

    /**
     * Function: assignRole
     *
     * Asigna un rol en un nodo anotando quién lo concede (como component/itemid de role_assignments en Moodle). Es idempotente: si ya
     * existe la misma combinación no duplica.
     *
     * Parameters:
     *
     *    userId     - Usuario.
     *    roleCode   - Código del rol.
     *    nodeId     - Nodo donde rige la asignación.
     *    sourceType - Tipo de origen (p. ej. una matrícula).
     *    sourceId   - Identificador del origen.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si el rol o el nodo no existen.
     */
    void assignRole(UUID userId, String roleCode, long nodeId, String sourceType, String sourceId);
    /**
     * Function: unassignRole
     *
     * Quita todos los roles que el origen dado concedió al usuario en el nodo.
     *
     * Parameters:
     *
     *    userId     - Usuario.
     *    nodeId     - Nodo.
     *    sourceType - Tipo de origen.
     *    sourceId   - Identificador del origen.
     */
    void unassignRole(UUID userId, long nodeId, String sourceType, String sourceId);
    /**
     * Function: rolesAt
     *
     * Parameters:
     *
     *    userId - Usuario.
     *    nodeId - Nodo.
     *
     * Returns:
     *
     *    Códigos de los roles asignados directamente en el nodo (no los heredados), de cualquier origen, sin repetir y ordenados.
     */
    List<String> rolesAt(UUID userId, long nodeId);

    /**
     * Function: grantMissingArchetypeDefaults
     *
     * Concede, en el nodo raíz de la institución actual, a cada rol los permisos por defecto de su arquetipo que no tenga en ese nodo
     * (MANAGER: todos; EDITING_TEACHER, TEACHER, STUDENT y AUTHENTICATED: los de «Profesor», «Profesor sin edición», «Estudiante» y
     * «Usuario»). No toca lo que ya hay (tampoco un PROHIBIT). Pensado para después de restaurar un respaldo hecho antes de que existieran
     * esos permisos. Devuelve lo concedido como «código-de-rol capability»; vacía la caché de decisiones al confirmar.
     *
     * Returns:
     *
     *    Lo concedido, como «código-de-rol capability»; vacío si no había nada que conceder.
     */
    List<String> grantMissingArchetypeDefaults();

    /**
     * Function: invalidateCaches
     *
     * Vacía la caché de decisiones (tras operaciones masivas como una restauración).
     */
    void invalidateCaches();
}
