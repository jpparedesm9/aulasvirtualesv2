package cloud.aulasvirtuales.lms.access.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.internal.domain.Permission;
import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import cloud.aulasvirtuales.lms.access.internal.domain.RoleAssignment;
import cloud.aulasvirtuales.lms.access.internal.domain.RoleCapability;
import cloud.aulasvirtuales.lms.access.internal.domain.ScopeNode;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleAssignmentRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleCapabilityRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.ScopeNodeRepository;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.DbStats;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import jakarta.persistence.EntityManagerFactory;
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
    @Autowired RoleAssignmentRepository assignments;
    @Autowired ScopeNodeRepository nodes;
    @Autowired TransactionTemplate tx;
    @Autowired EntityManagerFactory emf;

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

    private long childNode() {
        long system = permissions.systemNodeId();
        return tx.execute(s -> nodes.save(ScopeNode.childOf(nodes.findById(system).orElseThrow(), (short) 50, UUID.randomUUID())).getId());
    }

    @Test
    void assignRolesIsIdempotentAndKeepsRetainedRoles() {
        permissions.assignRoles(plainId, List.of("admin"));
        permissions.assignRoles(plainId, List.of("admin"));
        assertThat(permissions.rolesOf(plainId)).containsExactly("admin");
        permissions.assignRoles(plainId, List.of("admin", "user"));
        assertThat(permissions.rolesOf(plainId)).containsExactly("admin", "user");
        permissions.assignRoles(plainId, List.of("user", "user", "user"));
        assertThat(permissions.rolesOf(plainId)).containsExactly("user");
        assertThat(permissions.has(plainId, Capabilities.ROLES_MANAGE)).isFalse();
    }

    @Test
    void assignRolesWithUnknownCodeFailsWithoutChangingAnything() {
        permissions.assignRoles(plainId, List.of("admin"));
        assertThatThrownBy(() -> permissions.assignRoles(plainId, List.of("user", "nope")))
                .isInstanceOf(DomainException.class);
        assertThat(permissions.rolesOf(plainId)).containsExactly("admin");
    }

    @Test
    void assignRolesWithEmptyListKeepsProvisioningAssignment() {
        permissions.assignRoles(adminId, List.of());
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE)).isTrue();
        assertThat(permissions.rolesOf(adminId)).containsExactly("admin");
    }

    @Test
    void initializeTenantWorksWithoutPresetTenantContext() {
        UUID other = tx.execute(s -> tenants.save(new Tenant("init-" + System.nanoTime() % 1_000_000, "Init", "es")).getId());
        UUID otherAdmin = TenantContext.runAs(other, () ->
                tx.execute(s -> users.save(new AppUser("boss", "boss@init.test", "Boss", "es")).getId()));
        TenantContext.clear();
        permissions.initializeTenant(other, otherAdmin);
        TenantContext.set(other);
        assertThat(permissions.has(otherAdmin, Capabilities.USERS_MANAGE)).isTrue();
        assertThat(permissions.systemNodeId()).isPositive();
    }

    @Test
    void prohibitOnARoleTheUserDoesNotHoldIsIgnored() {
        tx.executeWithoutResult(s -> {
            Role guest = roles.save(new Role("guest", "Guest", null, 20));
            roleCaps.save(new RoleCapability(guest, Capabilities.USERS_MANAGE, nodes.findById(permissions.systemNodeId()).orElseThrow(), Permission.PROHIBIT));
        });
        service.evictAll();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE)).isTrue();
    }

    @Test
    void preventOnAnotherRoleDoesNotBlockAllowOnAdminRole() {
        long child = childNode();
        tx.executeWithoutResult(s -> {
            ScopeNode childNode = nodes.findById(child).orElseThrow();
            roleCaps.save(new RoleCapability(roles.findByCode("user").orElseThrow(), Capabilities.USERS_MANAGE, childNode, Permission.PREVENT));
            roleCaps.save(new RoleCapability(roles.findByCode("admin").orElseThrow(), Capabilities.USERS_MANAGE, childNode, Permission.ALLOW));
        });
        service.evictAll();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, child)).isTrue();
    }

    @Test
    void roleAssignedAtChildGrantsThereButNotAtSystem() {
        long system = permissions.systemNodeId();
        long child = childNode();
        tx.executeWithoutResult(s -> assignments.save(new RoleAssignment(plainId,
                roles.findByCode("admin").orElseThrow(), nodes.findById(child).orElseThrow(), "manual", "")));
        service.evictAll();
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, child)).isTrue();
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, system)).isFalse();
    }

    @Test
    void otherTenantsUserHasNothingHereAndSystemNodesDiffer() {
        long systemA = permissions.systemNodeId();
        UUID tenantB = tx.execute(s -> tenants.save(new Tenant("accb-" + System.nanoTime() % 1_000_000, "AccB", "es")).getId());
        UUID adminB = TenantContext.runAs(tenantB, () ->
                tx.execute(s -> users.save(new AppUser("adminb", "adminb@acc.test", "AdminB", "es")).getId()));
        permissions.initializeTenant(tenantB, adminB);
        assertThat(TenantContext.runAs(tenantB, () -> permissions.has(adminB, Capabilities.USERS_MANAGE))).isTrue();
        assertThat(TenantContext.runAs(tenantB, permissions::systemNodeId)).isNotEqualTo(systemA);
        // bajo el contexto del tenant A el administrador de B no tiene nada
        assertThat(permissions.has(adminB, Capabilities.USERS_MANAGE)).isFalse();
        assertThat(permissions.rolesOf(adminB)).isEmpty();
    }

    // ---- carga: {@code /api/auth/me} y {@code @perm.has} se ejecutan en cada petición

    @Test
    void capabilitiesOfHonoursProhibitLikeHas() {
        tx.executeWithoutResult(s -> roleCaps.save(new RoleCapability(roles.findByCode("user").orElseThrow(), Capabilities.USERS_MANAGE,
                nodes.findById(permissions.systemNodeId()).orElseThrow(), Permission.PROHIBIT)));
        service.evictAll();
        List<String> caps = permissions.capabilitiesOf(adminId);
        assertThat(caps).contains(Capabilities.ROLES_MANAGE).doesNotContain(Capabilities.USERS_MANAGE).isSorted();
        assertThat(caps).allMatch(code -> permissions.has(adminId, code));
        assertThat(permissions.capabilitiesOf(plainId)).doesNotContain(Capabilities.ROLES_MANAGE, Capabilities.USERS_MANAGE);
    }

    @Test
    void coldCapabilitiesOfResolvesEveryCapabilityInAFewStatements() {
        service.evictAll();
        DbStats db = DbStats.start(emf);
        assertThat(permissions.capabilitiesOf(adminId)).contains(Capabilities.USERS_MANAGE);
        assertThat(db.statements()).isLessThanOrEqualTo(6);
    }

    @Test
    void warmCapabilitiesOfDoesNotTouchTheDatabase() {
        permissions.capabilitiesOf(adminId);
        DbStats db = DbStats.start(emf);
        assertThat(permissions.capabilitiesOf(adminId)).contains(Capabilities.USERS_MANAGE);
        assertThat(db.statements()).isZero();
        assertThat(db.connections()).isZero();
    }

    @Test
    void aCachedDecisionOpensNoTransaction() {
        permissions.has(adminId, Capabilities.USERS_MANAGE);
        DbStats db = DbStats.start(emf);
        for (int i = 0; i < 20; i++) assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE)).isTrue();
        assertThat(db.connections()).isZero();
    }

    @Test
    void changingOnePersonsRolesKeepsEveryoneElsesCachedDecisions() {
        long system = permissions.systemNodeId();
        permissions.has(adminId, Capabilities.USERS_MANAGE, system);
        permissions.has(plainId, Capabilities.USERS_MANAGE, system);
        permissions.assignRoles(plainId, List.of("admin"));
        DbStats db = DbStats.start(emf);
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, system)).isTrue();
        assertThat(db.statements()).isZero();
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, system)).isTrue();   // la persona afectada sí se recalcula
    }

    @Test
    void aRoleGivenInACourseNodeIsSeenAtOnce() {
        long child = childNode();
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, child)).isFalse();
        permissions.assignRole(plainId, "admin", child, "enrol", "e1");
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, child)).isTrue();
        permissions.unassignRole(plainId, child, "enrol", "e1");
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, child)).isFalse();
    }

    @Test
    void deletingANodeForgetsTheDecisionsCachedUnderIt() {
        long child = childNode();
        permissions.assignRole(plainId, "admin", child, "enrol", "e1");
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, child)).isTrue();
        permissions.deleteNode(child);
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE, child)).isFalse();
    }
}
