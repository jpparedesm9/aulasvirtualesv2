package cloud.aulasvirtuales.lms.access.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.internal.domain.Permission;
import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import cloud.aulasvirtuales.lms.access.internal.domain.RoleCapability;
import cloud.aulasvirtuales.lms.access.internal.domain.ScopeNode;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleCapabilityRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.ScopeNodeRepository;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class PermissionServiceTest extends AbstractIntegrationTest {

    @Autowired Permissions permissions;
    @Autowired PermissionService service;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired RoleRepository roles;
    @Autowired RoleCapabilityRepository roleCaps;
    @Autowired ScopeNodeRepository nodes;
    @Autowired TransactionTemplate tx;

    UUID tenantId; UUID adminId; UUID plainId;

    @BeforeEach
    void seed() {
        tenantId = tx.execute(s -> tenants.save(new Tenant("acc-" + System.nanoTime() % 1_000_000, "Acc", "es")).getId());
        TenantContext.set(tenantId);
        adminId = tx.execute(s -> users.save(new AppUser("admin", "admin@acc.test", "Admin", "es")).getId());
        plainId = tx.execute(s -> users.save(new AppUser("plain", "plain@acc.test", "Plain", "es")).getId());
        permissions.initializeTenant(tenantId, adminId);
    }

    @AfterEach
    void clear() { TenantContext.clear(); service.evictAll(); }

    @Test
    void adminHasManagementCapabilitiesAndPlainUserDoesNot() {
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE)).isTrue();
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE)).isFalse();
        assertThat(permissions.rolesOf(adminId)).containsExactly("admin");
    }

    @Test
    void nearestDefinitionWinsAlongThePath() {
        long system = permissions.systemNodeId();
        long child = tx.execute(s -> nodes.save(ScopeNode.childOf(nodes.findById(system).orElseThrow(), (short) 50, UUID.randomUUID())).getId());
        Role admin = tx.execute(s -> roles.findByCode("admin").orElseThrow());
        tx.executeWithoutResult(s -> roleCaps.save(new RoleCapability(admin, Capabilities.USERS_MANAGE,
                nodes.findById(child).orElseThrow(), Permission.PREVENT)));
        service.evictAll();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, system)).isTrue();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, child)).isFalse();
    }

    @Test
    void prohibitAnywhereInChainBeatsAllow() {
        long system = permissions.systemNodeId();
        long child = tx.execute(s -> nodes.save(ScopeNode.childOf(nodes.findById(system).orElseThrow(), (short) 50, UUID.randomUUID())).getId());
        tx.executeWithoutResult(s -> {
            Role user = roles.findByCode("user").orElseThrow();
            roleCaps.save(new RoleCapability(user, Capabilities.USERS_MANAGE, nodes.findById(system).orElseThrow(), Permission.PROHIBIT));
            Role admin = roles.findByCode("admin").orElseThrow();
            roleCaps.save(new RoleCapability(admin, Capabilities.USERS_MANAGE, nodes.findById(child).orElseThrow(), Permission.ALLOW));
        });
        service.evictAll();
        // admin también es AUTHENTICATED (rol implícito) → el PROHIBIT del rol user le alcanza
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, child)).isFalse();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, system)).isFalse();
    }

    @Test
    void assignRolesReplacesManualAssignments() {
        permissions.assignRoles(plainId, List.of("admin"));
        assertThat(permissions.has(plainId, Capabilities.ROLES_MANAGE)).isTrue();
        permissions.assignRoles(plainId, List.of());
        assertThat(permissions.has(plainId, Capabilities.ROLES_MANAGE)).isFalse();
    }

    @Test
    void childPathIsPersistedAsParentPathPlusOwnId() {
        long system = permissions.systemNodeId();
        long child = tx.execute(s -> nodes.save(ScopeNode.childOf(nodes.findById(system).orElseThrow(), (short) 50, UUID.randomUUID())).getId());
        String systemPath = tx.execute(s -> nodes.findById(system).orElseThrow().getPath());
        String childPath = tx.execute(s -> nodes.findById(child).orElseThrow().getPath());
        assertThat(systemPath).isEqualTo(String.valueOf(system));
        assertThat(childPath).isEqualTo(system + "." + child);
    }
}
