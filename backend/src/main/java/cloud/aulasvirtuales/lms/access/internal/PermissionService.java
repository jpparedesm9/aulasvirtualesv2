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
 * Implementación de {@link Permissions}. Evalúa una capacidad recorriendo la cadena de nodos desde el contexto consultado hasta la raíz:
 * reúne los roles que el usuario tiene asignados en esa cadena (más el de arquetipo AUTHENTICATED, que todos tienen), un PROHIBIT de
 * cualquiera de ellos veta, y si no, de cada rol cuenta su definición más cercana al nodo y basta un ALLOW.
 *
 * Caché: las decisiones se guardan por institución y persona durante 60 segundos (hasta 20.000 personas), y el nodo raíz de cada
 * institución también. Las escrituras descartan lo afectado después del commit para que una lectura concurrente no vuelva a cachear
 * datos viejos; otra réplica tarda como mucho esos 60 segundos en enterarse. Las lecturas con caché no abren transacción, para no tomar
 * una conexión del pool en cada petición.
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
     * Lo que no está en caché se lee aquí (REQUIRED: se une a la transacción del llamador si la hay). Las lecturas con caché no llevan
     * {@code @Transactional}: {@code @perm.has} y {@code /api/auth/me} corren en cada petición y anotadas tomaban una conexión del pool
     * aunque la respuesta ya estuviera en memoria.
     */
    private final TransactionTemplate readTx;
    /**
     * Decisiones ya calculadas, agrupadas por persona: un cambio en los roles de alguien descarta solo lo suyo (cada matrícula asigna
     * un rol; vaciarlo todo obligaba a recalcular a todas las instituciones). Quien calculaba mientras se descartaba escribe en un mapa
     * que ya no está en la caché. Caducan a los 60 s, que es también lo que tarda la otra réplica en ver un cambio.
     */
    private final Cache<UserKey, ConcurrentMap<Grant, Boolean>> cache = Caffeine.newBuilder()
            .expireAfterWrite(TTL).maximumSize(20_000).build();
    /** Nodo raíz de cada institución: no cambia salvo al restaurar un respaldo (que vacía las cachés). */
    private final Cache<UUID, Long> systemNodes = Caffeine.newBuilder().expireAfterWrite(TTL).maximumSize(10_000).build();
    /** Catálogo de capacidades, ordenado: solo lo cambian las migraciones. */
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
     * De {@code capabilities}, las que la persona tiene en el nodo. Por capacidad: un PROHIBIT de cualquiera de sus roles en la cadena
     * la veta; si no, de cada rol cuenta su definición más cercana al nodo y basta un ALLOW.
     */
    private Set<String> evaluate(UUID userId, Collection<String> capabilities, long nodeId) {
        List<ScopeNode> chain = nodes.chainOf(nodeId);                  // del más profundo al raíz
        if (chain.isEmpty()) return Set.of();
        List<Long> chainIds = chain.stream().map(ScopeNode::getId).toList();
        Map<Long, Integer> depthOf = new HashMap<>();
        for (int i = 0; i < chain.size(); i++) depthOf.put(chain.get(i).getId(), chain.size() - i); // raíz = 1

        Set<UUID> roleIds = assignments.findByUserInNodes(userId, chainIds).stream()
                .map(a -> a.getRole().getId()).collect(Collectors.toCollection(HashSet::new));
        roles.findByArchetype(Role.ARCHETYPE_AUTHENTICATED).ifPresent(r -> roleIds.add(r.getId()));
        if (roleIds.isEmpty()) return Set.of();

        Set<String> prohibited = new HashSet<>();
        Map<String, Map<UUID, RoleCapability>> nearestByRole = new HashMap<>();
        for (RoleCapability rc : roleCaps.findFor(roleIds, capabilities, chainIds)) {
            if (rc.getPermission() == Permission.PROHIBIT) {            // PROHIBIT absoluto en la cadena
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
        forgetTenant(tenantId); // la transacción propia ya hizo commit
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
     * Lo que falte por decidir se resuelve de una vez (antes: una evaluación de cuatro consultas por capacidad).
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
        if (!granted.isEmpty()) forgetTenantAfterCommit();
        return granted;
    }

    /**
     * Function: forgetUserAfterCommit
     *
     * Cambiaron los roles de una persona: solo sus decisiones dejan de valer.
     */
    private void forgetUserAfterCommit(UUID userId) {
        UserKey key = new UserKey(TenantContext.require(), userId);
        afterCommit(() -> cache.invalidate(key));
    }

    /**
     * Function: forgetTenantAfterCommit
     *
     * Cambió el árbol o lo que conceden los roles: dejan de valer las decisiones de toda la institución (y solo de ella).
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
     * Tras el commit, para que un {@code has()} concurrente no vuelva a cachear datos previos. Sin transacción activa ejecuta la acción al
     * momento.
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
     * Vacía todas las cachés (decisiones, nodos raíz y catálogo de capacidades), de todas las instituciones.
     */
    public void evictAll() {
        cache.invalidateAll();
        systemNodes.invalidateAll();
        capabilityCodes = null;
    }
}
