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
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PermissionService implements Permissions {

    private record Key(UUID tenantId, UUID userId, String capability, long nodeId) { }

    private final ScopeNodeRepository nodes;
    private final RoleRepository roles;
    private final RoleCapabilityRepository roleCaps;
    private final RoleAssignmentRepository assignments;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate newTx;
    private final Cache<Key, Boolean> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(100_000).build();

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
    }

    @Override
    @Transactional(readOnly = true)
    public boolean has(UUID userId, String capability) {
        return has(userId, capability, systemNodeId());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean has(UUID userId, String capability, long nodeId) {
        Key key = new Key(TenantContext.require(), userId, capability, nodeId);
        return cache.get(key, k -> evaluate(userId, capability, nodeId));
    }

    private boolean evaluate(UUID userId, String capability, long nodeId) {
        List<ScopeNode> chain = nodes.chainOf(nodeId);                  // del más profundo al raíz
        if (chain.isEmpty()) return false;
        List<Long> chainIds = chain.stream().map(ScopeNode::getId).toList();
        Map<Long, Integer> depthOf = new HashMap<>();
        for (int i = 0; i < chain.size(); i++) depthOf.put(chain.get(i).getId(), chain.size() - i); // raíz = 1

        Set<UUID> roleIds = assignments.findByUserInNodes(userId, chainIds).stream()
                .map(a -> a.getRole().getId()).collect(Collectors.toCollection(HashSet::new));
        roles.findByArchetype(Role.ARCHETYPE_AUTHENTICATED).ifPresent(r -> roleIds.add(r.getId()));
        if (roleIds.isEmpty()) return false;

        boolean anyAllow = false;
        Map<UUID, RoleCapability> nearestByRole = new HashMap<>();
        for (RoleCapability rc : roleCaps.findFor(roleIds, capability, chainIds)) {
            if (rc.getPermission() == Permission.PROHIBIT) return false;    // PROHIBIT absoluto en la cadena
            RoleCapability current = nearestByRole.get(rc.getRole().getId());
            if (current == null || depthOf.get(rc.getNode().getId()) > depthOf.get(current.getNode().getId())) {
                nearestByRole.put(rc.getRole().getId(), rc);
            }
        }
        for (RoleCapability rc : nearestByRole.values()) {
            if (rc.getPermission() == Permission.ALLOW) anyAllow = true;
        }
        return anyAllow;
    }

    @Override
    @Transactional(readOnly = true)
    public long systemNodeId() {
        return nodes.findByLevel(ScopeNode.LEVEL_SYSTEM)
                .orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED)).getId();
    }

    /**
     * Crea el nodo SYSTEM, los roles base y la asignación del administrador en una transacción propia.
     * {@code runAs} debe envolver a la transacción, nunca al revés: la sesión de Hibernate resuelve el tenant
     * (y el {@code set_config} de la RLS) al abrirse la transacción, antes de ejecutar el cuerpo.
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
        cache.invalidateAll(); // la transacción propia ya hizo commit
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

    @Override
    @Transactional(readOnly = true)
    public List<String> capabilitiesOf(UUID userId) {
        List<String> all = jdbc.queryForList("SELECT code FROM capability ORDER BY code", String.class);
        return all.stream().filter(code -> has(userId, code)).toList();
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
        invalidateAfterCommit();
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
        invalidateAfterCommit();
    }

    @Override
    @Transactional
    public void deleteNode(long nodeId) {
        ScopeNode node = nodes.findById(nodeId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        nodes.deleteSubtree(node.getPath());
        invalidateAfterCommit();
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
        invalidateAfterCommit();
    }

    @Override
    @Transactional
    public void unassignRole(UUID userId, long nodeId, String sourceType, String sourceId) {
        assignments.deleteBySource(userId, nodeId, sourceType, sourceId);
        invalidateAfterCommit();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> rolesAt(UUID userId, long nodeId) {
        return assignments.findByUserInNodes(userId, List.of(nodeId)).stream().map(a -> a.getRole().getCode())
                .distinct().sorted().toList();
    }

    @Override
    public void invalidateCaches() { cache.invalidateAll(); }

    @Override
    @Transactional
    public List<String> grantMissingArchetypeDefaults() {
        // SQL directo (la RLS acota la institución): se llama en la misma transacción que acaba de escribir role y scope_node por JDBC.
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
        if (!granted.isEmpty()) invalidateAfterCommit();
        return granted;
    }

    /** Invalida tras el commit para que un {@code has()} concurrente no vuelva a cachear datos previos. */
    private void invalidateAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { cache.invalidateAll(); }
            });
        } else {
            cache.invalidateAll();
        }
    }

    public void evictAll() { cache.invalidateAll(); }
}
