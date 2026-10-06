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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PermissionService implements Permissions {

    private record Key(UUID tenantId, UUID userId, String capability, long nodeId) { }

    private final ScopeNodeRepository nodes;
    private final RoleRepository roles;
    private final RoleCapabilityRepository roleCaps;
    private final RoleAssignmentRepository assignments;
    private final Cache<Key, Boolean> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(100_000).build();

    public PermissionService(ScopeNodeRepository nodes, RoleRepository roles,
                             RoleCapabilityRepository roleCaps, RoleAssignmentRepository assignments) {
        this.nodes = nodes;
        this.roles = roles;
        this.roleCaps = roleCaps;
        this.assignments = assignments;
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

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void initializeTenant(UUID tenantId, UUID adminUserId) {
        TenantContext.runAs(tenantId, () -> {
            ScopeNode system = nodes.saveAndFlush(ScopeNode.system(tenantId));
            Role admin = roles.save(new Role("admin", "Administrador", Role.ARCHETYPE_MANAGER, 0));
            Role user = roles.save(new Role("user", "Usuario", Role.ARCHETYPE_AUTHENTICATED, 10));
            for (String cap : Capabilities.ALL) {
                roleCaps.save(new RoleCapability(admin, cap, system, Permission.ALLOW));
            }
            assignments.save(new RoleAssignment(adminUserId, admin, system, "provisioning", tenantId.toString()));
            nodes.flush();
        });
        cache.invalidateAll();
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoleView> roles() {
        return roles.findAllByOrderBySortOrder().stream()
                .map(r -> new RoleView(r.getId(), r.getCode(), r.getName(), r.getArchetype())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> rolesOf(UUID userId) {
        return assignments.findByUser(userId).stream().map(a -> a.getRole().getCode()).distinct().sorted().toList();
    }

    @Override
    @Transactional
    public void assignRoles(UUID userId, List<String> roleCodes) {
        long systemId = systemNodeId();
        ScopeNode system = nodes.findById(systemId).orElseThrow();
        assignments.deleteAll(assignments.findByUserIdAndNodeIdAndSourceType(userId, systemId, "manual"));
        for (String code : roleCodes) {
            Role role = roles.findByCode(code).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            assignments.save(new RoleAssignment(userId, role, system, "manual", ""));
        }
        cache.invalidateAll();
    }

    public void evictAll() { cache.invalidateAll(); }
}
