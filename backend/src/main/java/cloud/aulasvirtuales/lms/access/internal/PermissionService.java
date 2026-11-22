package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.access.internal.domain.*;
import cloud.aulasvirtuales.lms.access.internal.repo.*;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PermissionService
 *
 * Implementation of {@link Permissions}. Evaluates a capability by walking the chain of nodes from the queried context up to the root:
 * it gathers the roles the user has assigned in that chain (plus the AUTHENTICATED archetype one, which everyone has), a PROHIBIT from
 * any of them vetoes, and otherwise each role's definition closest to the node counts and a single ALLOW is enough.
 *
 * Cache: decisions are stored per institution and person for 60 seconds (up to 20,000 people), and so is each institution's root
 * node. Writes discard what they affect after the commit so that a concurrent read does not cache stale data again; another replica
 * takes at most those 60 seconds to find out. Cached reads do not open a transaction, so as not to take a pool connection on every
 * request.
 */
@Service
public class PermissionService implements Permissions {

    private record UserKey(UUID tenantId, UUID userId) { }

    private record Grant(String capability, long nodeId) { }

    private static final Duration TTL = Duration.ofSeconds(60);

    private final ScopeNodeRepository nodes;
    private final RoleRepository roles;
    private final RoleCapabilityRepository roleCaps;
    private final RoleAssignmentRepository assignments;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate newTx;
    /**
     * Whatever is not cached is read here (REQUIRED: joins the caller's transaction if there is one). Cached reads do not carry
     * {@code @Transactional}: {@code @perm.has} and {@code /api/auth/me} run on every request and, when annotated, they took a pool
     * connection even though the answer was already in memory.
     */
    private final TransactionTemplate readTx;
    /**
     * Decisions already computed, grouped by person: a change in someone's roles discards only theirs (each enrollment assigns a role;
     * emptying everything forced recomputing for all institutions). Whoever was computing while it was being discarded writes into a map
     * that is no longer in the cache. They expire after 60 s, which is also how long the other replica takes to see a change.
     */
    private final Cache<UserKey, ConcurrentMap<Grant, Boolean>> cache = Caffeine.newBuilder()
            .expireAfterWrite(TTL).maximumSize(20_000).build();
    /** Root node of each institution: it does not change except when restoring a backup (which empties the caches). */
    private final Cache<UUID, Long> systemNodes = Caffeine.newBuilder().expireAfterWrite(TTL).maximumSize(10_000).build();
    /** Capability catalog, sorted: only migrations change it. */
    private volatile List<String> capabilityCodes;

    public PermissionService(ScopeNodeRepository nodes, RoleRepository roles,
                             RoleCapabilityRepository roleCaps, RoleAssignmentRepository assignments,
                             PlatformTransactionManager txManager, JdbcTemplate jdbc) {
        this.nodes = nodes;
        this.roles = roles;
        this.roleCaps = roleCaps;
        this.assignments = assignments;
        this.jdbc = jdbc;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
    }

    @Override
    public boolean has(UUID userId, String capability) {
        return has(userId, capability, systemNodeId());
    }

    @Override
    public boolean has(UUID userId, String capability, long nodeId) {
        ConcurrentMap<Grant, Boolean> decisions = decisionsOf(userId);
        Grant grant = new Grant(capability, nodeId);
        Boolean cached = decisions.get(grant);
        if (cached != null) return cached;
        boolean allowed = readTx.execute(status -> evaluate(userId, List.of(capability), nodeId)).contains(capability);
        decisions.put(grant, allowed);
        return allowed;
    }

    private ConcurrentMap<Grant, Boolean> decisionsOf(UUID userId) {
        return cache.get(new UserKey(TenantContext.require(), userId), key -> new ConcurrentHashMap<>());
    }

    /**
     * Function: evaluate
     *
     * Of {@code capabilities}, those the person has at the node. Per capability: a PROHIBIT from any of their roles in the chain
     * vetoes it; otherwise each role's definition closest to the node counts and a single ALLOW is enough.
     */
    private Set<String> evaluate(UUID userId, Collection<String> capabilities, long nodeId) {
        List<ScopeNode> chain = nodes.chainOf(nodeId);                  // from the deepest to the root
        if (chain.isEmpty()) return Set.of();
        List<Long> chainIds = chain.stream().map(ScopeNode::getId).toList();
        Map<Long, Integer> depthOf = new HashMap<>();
        for (int i = 0; i < chain.size(); i++) depthOf.put(chain.get(i).getId(), chain.size() - i); // root = 1

        Set<UUID> roleIds = assignments.findByUserInNodes(userId, chainIds).stream()
                .map(a -> a.getRole().getId()).collect(Collectors.toCollection(HashSet::new));
        roles.findByArchetype(Role.ARCHETYPE_AUTHENTICATED).ifPresent(r -> roleIds.add(r.getId()));
        if (roleIds.isEmpty()) return Set.of();

        Set<String> prohibited = new HashSet<>();
        Map<String, Map<UUID, RoleCapability>> nearestByRole = new HashMap<>();
        for (RoleCapability rc : roleCaps.findFor(roleIds, capabilities, chainIds)) {
            if (rc.getPermission() == Permission.PROHIBIT) {            // absolute PROHIBIT in the chain
                prohibited.add(rc.getCapabilityCode());
                continue;
            }
            Map<UUID, RoleCapability> ofCapability = nearestByRole.computeIfAbsent(rc.getCapabilityCode(), code -> new HashMap<>());
            RoleCapability current = ofCapability.get(rc.getRole().getId());
            if (current == null || depthOf.get(rc.getNode().getId()) > depthOf.get(current.getNode().getId())) {
                ofCapability.put(rc.getRole().getId(), rc);
            }
        }
        Set<String> allowed = new HashSet<>();
        nearestByRole.forEach((code, ofCapability) -> {
            if (!prohibited.contains(code) && ofCapability.values().stream().anyMatch(rc -> rc.getPermission() == Permission.ALLOW)) {
                allowed.add(code);
            }
        });
        return allowed;
    }

    @Override
    public long systemNodeId() {
        UUID tenant = TenantContext.require();
        Long cached = systemNodes.getIfPresent(tenant);
        if (cached != null) return cached;
        long id = readTx.execute(status -> nodes.findByLevel(ScopeNode.LEVEL_SYSTEM)
                .orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED)).getId());
        systemNodes.put(tenant, id);
        return id;
    }

    /**
     * Function: initializeTenant
     *
     * Creates the SYSTEM node, the base roles and the administrator's assignment in its own transaction.
     * {@code runAs} must wrap the transaction, never the other way around: the Hibernate session resolves the tenant
     * (and the RLS {@code set_config}) when the transaction opens, before running the body.
     */
    @Override
    public void initializeTenant(UUID tenantId, UUID adminUserId) {
        TenantContext.runAs(tenantId, () -> newTx.executeWithoutResult(status -> {
            ScopeNode system = nodes.saveAndFlush(ScopeNode.system(tenantId));
            Role admin = null;
            for (DefaultRoles.Def def : DefaultRoles.ALL) {
                Role role = roles.save(new Role(def.code(), def.name(), def.archetype(), def.sortOrder()));
                if ("admin".equals(def.code())) admin = role;
                for (String cap : def.capabilities()) roleCaps.save(new RoleCapability(role, cap, system, Permission.ALLOW));
            }
            assignments.save(new RoleAssignment(adminUserId, admin, system, "provisioning", tenantId.toString()));
            nodes.flush();
        }));
        forgetTenant(tenantId); // the own transaction has already committed
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoleView> roles() {
        return roles.findAllByOrderBySortOrder().stream()
                .map(r -> new RoleView(r.getId(), r.getCode(), r.getName(), r.getArchetype())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<RoleView> role(String code) {
        return roles.findByCode(code).map(r -> new RoleView(r.getId(), r.getCode(), r.getName(), r.getArchetype()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoleView> courseRoles() {
        return roles().stream().filter(RoleView::isCourseRole).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> rolesOf(UUID userId) {
        return assignments.findByUser(userId).stream().map(a -> a.getRole().getCode()).distinct().sorted().toList();
    }

    /**
     * Function: capabilitiesOf
     *
     * What is left to decide is resolved all at once (before: an evaluation of four queries per capability).
     */
    @Override
    public List<String> capabilitiesOf(UUID userId) {
        long node = systemNodeId();
        ConcurrentMap<Grant, Boolean> decisions = decisionsOf(userId);
        List<String> all = capabilityCodes();
        List<String> pending = all.stream().filter(code -> !decisions.containsKey(new Grant(code, node))).toList();
        if (!pending.isEmpty()) {
            Set<String> allowed = readTx.execute(status -> evaluate(userId, pending, node));
            for (String code : pending) decisions.put(new Grant(code, node), allowed.contains(code));
        }
        return all.stream().filter(code -> decisions.getOrDefault(new Grant(code, node), false)).toList();
    }

    private List<String> capabilityCodes() {
        List<String> codes = capabilityCodes;
        if (codes == null) {
            codes = List.copyOf(readTx.execute(status -> jdbc.queryForList("SELECT code FROM capability ORDER BY code", String.class)));
            capabilityCodes = codes;
        }
        return codes;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> usersWithRole(String roleCode) {
        return assignments.findUserIdsByRoleCode(roleCode);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> usersWithCapability(String capability) {
        long systemId = systemNodeId();
        return assignments.findUserIdsWithCapabilityAt(systemId, capability).stream()
                .filter(userId -> has(userId, capability, systemId)).toList();
    }

    @Override
    @Transactional
    public void assignRoles(UUID userId, List<String> roleCodes) {
        long systemId = systemNodeId();
        ScopeNode system = nodes.findById(systemId).orElseThrow();
        Map<UUID, Role> wanted = new LinkedHashMap<>();
        for (String code : new LinkedHashSet<>(roleCodes)) {
            Role role = roles.findByCode(code).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            wanted.put(role.getId(), role);
        }
        Set<UUID> alreadyAssigned = new HashSet<>();
        List<RoleAssignment> toDelete = new ArrayList<>();
        for (RoleAssignment a : assignments.findByUserIdAndNodeIdAndSourceType(userId, systemId, "manual")) {
            UUID roleId = a.getRole().getId();
            if (wanted.containsKey(roleId)) alreadyAssigned.add(roleId); else toDelete.add(a);
        }
        assignments.deleteAll(toDelete);
        for (Role role : wanted.values()) {
            if (!alreadyAssigned.contains(role.getId())) {
                assignments.save(new RoleAssignment(userId, role, system, "manual", ""));
            }
        }
        forgetUserAfterCommit(userId);
    }

    @Override
    @Transactional
    public long createNode(short level, UUID refId, long parentNodeId) {
        ScopeNode parent = nodes.findById(parentNodeId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        ScopeNode child = nodes.saveAndFlush(ScopeNode.childOf(parent, level, refId));
        nodes.flush();
        return child.getId();
    }

    @Override
    @Transactional
    public void moveNode(long nodeId, long newParentNodeId) {
        ScopeNode node = nodes.findById(nodeId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        ScopeNode parent = nodes.findById(newParentNodeId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (nodes.isWithin(parent.getId(), node.getId())) throw new DomainException(ErrorCode.CONFLICT);
        String oldPath = node.getPath();
        String newPath = parent.getPath() + "." + node.getId();
        if (oldPath.equals(newPath)) return;
        nodes.moveSubtree(oldPath, newPath);
        forgetTenantAfterCommit();
    }

    @Override
    @Transactional
    public void deleteNode(long nodeId) {
        ScopeNode node = nodes.findById(nodeId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        nodes.deleteSubtree(node.getPath());
        forgetTenantAfterCommit();
    }

    @Override
    @Transactional
    public void assignRole(UUID userId, String roleCode, long nodeId, String sourceType, String sourceId) {
        Role role = roles.findByCode(roleCode).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        ScopeNode node = nodes.findById(nodeId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        boolean exists = assignments.findByUserInNodes(userId, List.of(nodeId)).stream()
                .anyMatch(a -> a.getRole().getId().equals(role.getId()) && a.getSourceType().equals(sourceType)
                        && a.getSourceId().equals(sourceId));
        if (!exists) assignments.save(new RoleAssignment(userId, role, node, sourceType, sourceId));
        forgetUserAfterCommit(userId);
    }

    @Override
    @Transactional
    public void unassignRole(UUID userId, long nodeId, String sourceType, String sourceId) {
        assignments.deleteBySource(userId, nodeId, sourceType, sourceId);
        forgetUserAfterCommit(userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> rolesAt(UUID userId, long nodeId) {
        return assignments.findByUserInNodes(userId, List.of(nodeId)).stream().map(a -> a.getRole().getCode())
                .distinct().sorted().toList();
    }

    @Override
    public void invalidateCaches() { evictAll(); }

    @Override
    @Transactional
    public List<String> grantMissingArchetypeDefaults() {
        // Direct SQL (RLS bounds the institution): called in the same transaction that has just written role and scope_node via JDBC.
        UUID tenant = TenantContext.require();
        List<Long> system = jdbc.queryForList("SELECT id FROM scope_node WHERE level = ? ORDER BY id LIMIT 1", Long.class, ScopeNode.LEVEL_SYSTEM);
        if (system.isEmpty()) return List.of();
        List<String> granted = new ArrayList<>();
        for (Map<String, Object> role : jdbc.queryForList("SELECT id, code, archetype FROM role ORDER BY sort_order, code")) {
            List<String> defaults = DefaultRoles.capabilitiesOf(String.valueOf(role.get("archetype")));
            if (defaults.isEmpty()) continue;
            List<String> added = jdbc.queryForList("INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)"
                            + " SELECT gen_random_uuid(), ?, ?, c.code, ?, 1 FROM unnest(?::text[]) AS c(code)"
                            + " ON CONFLICT DO NOTHING RETURNING capability_code", String.class,
                    tenant, role.get("id"), system.get(0), defaults.toArray(String[]::new));
            added.stream().sorted().forEach(cap -> granted.add(role.get("code") + " " + cap));
        }
        if (!granted.isEmpty()) forgetTenantAfterCommit();
        return granted;
    }

    /**
     * Function: forgetUserAfterCommit
     *
     * A person's roles changed: only their decisions stop being valid.
     */
    private void forgetUserAfterCommit(UUID userId) {
        UserKey key = new UserKey(TenantContext.require(), userId);
        afterCommit(() -> cache.invalidate(key));
    }

    /**
     * Function: forgetTenantAfterCommit
     *
     * The tree or what the roles grant changed: the decisions of the whole institution (and only of it) stop being valid.
     */
    private void forgetTenantAfterCommit() {
        UUID tenant = TenantContext.require();
        afterCommit(() -> forgetTenant(tenant));
    }

    private void forgetTenant(UUID tenant) {
        cache.asMap().keySet().removeIf(key -> key.tenantId().equals(tenant));
        systemNodes.invalidate(tenant);
    }

    /**
     * Function: afterCommit
     *
     * After the commit, so that a concurrent {@code has()} does not cache previous data again. With no active transaction it runs the
     * action immediately.
     */
    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { action.run(); }
            });
        } else {
            action.run();
        }
    }

    /**
     * Function: evictAll
     *
     * Empties all the caches (decisions, root nodes and capability catalog), for all institutions.
     */
    public void evictAll() {
        cache.invalidateAll();
        systemNodes.invalidateAll();
        capabilityCodes = null;
    }
}
