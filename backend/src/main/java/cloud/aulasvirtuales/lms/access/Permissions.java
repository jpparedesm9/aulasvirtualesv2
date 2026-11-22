package cloud.aulasvirtuales.lms.access;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Permissions
 *
 * Public API of the access module: roles, capabilities and the context tree of the current institution (each call uses
 * {@code TenantContext}). The model imitates Moodle's: roles are assigned at a tree node (system, category, course) and inherited
 * downward; for each capability the definition of each role closest to the queried node wins, an ALLOW from any role is enough, and a
 * PROHIBIT anywhere in the chain always vetoes. In addition, every authenticated user implicitly receives the AUTHENTICATED archetype
 * role («Usuario»). Capability names are in {@link Capabilities}; the tree levels are in {@link ScopeLevels}.
 *
 * Decisions are cached for 60 seconds per person, so a change made on another replica may take that long to show up.
 * Methods that modify the tree or the assignments discard the affected cache when the transaction commits.
 */
public interface Permissions {

    /**
     * Function: has
     *
     * Parameters:
     *
     *    userId     - User to check.
     *    capability - Capability code (see {@link Capabilities}).
     *
     * Returns:
     *
     *    true if the user has the capability at the root node of the current institution.
     */
    boolean has(UUID userId, String capability);

    /**
     * Function: has
     *
     * Same as {@link #has(UUID, String)} but at a specific tree node (e.g. a course), where the assignments of its ancestors also
     * count.
     *
     * Parameters:
     *
     *    userId     - User to check.
     *    capability - Capability code.
     *    nodeId     - Context tree node.
     *
     * Returns:
     *
     *    true if the user has the capability at that node.
     */
    boolean has(UUID userId, String capability, long nodeId);

    /**
     * Function: systemNodeId
     *
     * Returns:
     *
     *    The id of the root node (SYSTEM level) of the current institution.
     *
     * Throws:
     *
     *    DomainException with {@code TENANT_REQUIRED} if there is no active institution or it has no root node yet.
     */
    long systemNodeId();

    /**
     * Function: initializeTenant
     *
     * Creates, for a new institution, its root node, the default roles with their permissions and the admin role assignment.
     *
     * Parameters:
     *
     *    tenantId    - Newly created institution.
     *    adminUserId - First administrator.
     */
    void initializeTenant(UUID tenantId, UUID adminUserId);

    /**
     * Function: roles
     *
     * Returns:
     *
     *    All the roles of the current institution, sorted by their display order.
     */
    List<RoleView> roles();

    /**
     * Function: role
     *
     * Parameters:
     *
     *    code - Role code.
     *
     * Returns:
     *
     *    The role with that code, or empty if it does not exist.
     */
    Optional<RoleView> role(String code);

    /**
     * Function: courseRoles
     *
     * Returns:
     *
     *    Roles that can be assigned on enrollment (archetypes EDITING_TEACHER, TEACHER and STUDENT).
     */
    List<RoleView> courseRoles();

    /**
     * Function: rolesOf
     *
     * Parameters:
     *
     *    userId - User.
     *
     * Returns:
     *
     *    Codes of the roles the user has assigned at any node, without repeats and sorted. Does not include the implicit «Usuario» role.
     */
    List<String> rolesOf(UUID userId);

    /**
     * Function: capabilitiesOf
     *
     * Effective capabilities of the user at the institution's root node (nearest-wins, absolute PROHIBIT).
     *
     * Parameters:
     *
     *    userId - User.
     *
     * Returns:
     *
     *    Capability codes sorted alphabetically.
     */
    List<String> capabilitiesOf(UUID userId);

    /**
     * Function: assignRoles
     *
     * Leaves the user with exactly these manual roles at the root node: adds the missing ones and removes the manual ones that are
     * left over. Does not touch assignments with another origin (e.g. enrollments).
     *
     * Parameters:
     *
     *    userId    - User.
     *    roleCodes - Codes of the desired roles.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if any code does not exist.
     */
    void assignRoles(UUID userId, List<String> roleCodes);

    /**
     * Function: usersWithRole
     *
     * Users of the current institution with an assignment (of any origin) of the given role.
     *
     * Parameters:
     *
     *    roleCode - Role code.
     *
     * Returns:
     *
     *    User identifiers.
     */
    List<UUID> usersWithRole(String roleCode);

    /**
     * Function: usersWithCapability
     *
     * Users of the current institution that have {@code capability} at the root node (what {@code @perm.has(...)} checks), whichever
     * role grants it; respects PROHIBIT. Only counts those with some assignment at the root (not the implicit «Usuario» role).
     *
     * Parameters:
     *
     *    capability - Capability code.
     *
     * Returns:
     *
     *    User identifiers.
     */
    List<UUID> usersWithCapability(String capability);

    // ---- context tree (categories, courses)
    /**
     * Function: createNode
     *
     * Creates a child node of {@code parentNodeId} and returns its id.
     *
     * Parameters:
     *
     *    level        - Node level (see {@link ScopeLevels}).
     *    refId        - Identifier of the entity it represents (category, course).
     *    parentNodeId - Parent node.
     *
     * Returns:
     *
     *    The id of the created node.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the parent does not exist.
     */
    long createNode(short level, UUID refId, long parentNodeId);
    /**
     * Function: moveNode
     *
     * Relocates the node (and its subtree) under another parent and discards the institution's cached decisions.
     *
     * Parameters:
     *
     *    nodeId          - Node to move.
     *    newParentNodeId - New parent.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} (409) if the destination is the node itself or a descendant, or {@code NOT_FOUND} if any node does not exist.
     */
    void moveNode(long nodeId, long newParentNodeId);
    /**
     * Function: deleteNode
     *
     * Deletes the node and its subtree, with their assignments and permissions.
     *
     * Parameters:
     *
     *    nodeId - Node to delete.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if it does not exist.
     */
    void deleteNode(long nodeId);

    // ---- assignments with an "owner" (source_type/source_id), like component/itemid of role_assignments in Moodle

    /**
     * Function: assignRole
     *
     * Assigns a role at a node recording who grants it (like component/itemid of role_assignments in Moodle). It is idempotent: if the
     * same combination already exists it does not duplicate it.
     *
     * Parameters:
     *
     *    userId     - User.
     *    roleCode   - Role code.
     *    nodeId     - Node where the assignment applies.
     *    sourceType - Origin type (e.g. an enrollment).
     *    sourceId   - Origin identifier.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the role or the node do not exist.
     */
    void assignRole(UUID userId, String roleCode, long nodeId, String sourceType, String sourceId);
    /**
     * Function: unassignRole
     *
     * Removes all the roles that the given origin granted to the user at the node.
     *
     * Parameters:
     *
     *    userId     - User.
     *    nodeId     - Node.
     *    sourceType - Origin type.
     *    sourceId   - Origin identifier.
     */
    void unassignRole(UUID userId, long nodeId, String sourceType, String sourceId);
    /**
     * Function: rolesAt
     *
     * Parameters:
     *
     *    userId - User.
     *    nodeId - Node.
     *
     * Returns:
     *
     *    Codes of the roles assigned directly at the node (not the inherited ones), of any origin, without repeats and sorted.
     */
    List<String> rolesAt(UUID userId, long nodeId);

    /**
     * Function: grantMissingArchetypeDefaults
     *
     * Grants, at the root node of the current institution, to each role the default permissions of its archetype that it lacks at that
     * node (MANAGER: all of them; EDITING_TEACHER, TEACHER, STUDENT and AUTHENTICATED: those of «Profesor», «Profesor sin edición»,
     * «Estudiante» and «Usuario»). Does not touch what is already there (not even a PROHIBIT). Meant for after restoring a backup made
     * before those permissions existed. Returns what was granted as «role-code capability»; empties the decision cache on commit.
     *
     * Returns:
     *
     *    What was granted, as «role-code capability»; empty if there was nothing to grant.
     */
    List<String> grantMissingArchetypeDefaults();

    /**
     * Function: invalidateCaches
     *
     * Empties the decision cache (after bulk operations such as a restore).
     */
    void invalidateCaches();
}
