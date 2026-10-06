package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class RowLevelSecurityTest extends AbstractIntegrationTest {

    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;
    @Autowired EntityManager em;

    UUID tenantA;
    UUID tenantB;

    @BeforeEach
    void setUp() {
        String n = String.valueOf(System.nanoTime() % 1_000_000);
        tenantA = tx.execute(s -> tenants.save(new Tenant("rls-a-" + n, "A", "es")).getId());
        tenantB = tx.execute(s -> tenants.save(new Tenant("rls-b-" + n, "B", "es")).getId());
        TenantContext.runAs(tenantA, () -> tx.executeWithoutResult(s ->
                users.save(new AppUser("ana", "ana@a.test", "Ana", "es"))));
        TenantContext.runAs(tenantB, () -> tx.executeWithoutResult(s ->
                users.save(new AppUser("bruno", "bruno@b.test", "Bruno", "es"))));
    }

    @AfterEach
    void clear() { TenantContext.clear(); }

    @Test
    void hibernateFillsTenantIdAndFiltersByTenant() {
        var inA = TenantContext.runAs(tenantA, () -> tx.execute(s -> users.findAll()));
        assertThat(inA).extracting(AppUser::getUsername).containsExactly("ana");
        assertThat(inA.get(0).getTenantId()).isEqualTo(tenantA);

        var inB = TenantContext.runAs(tenantB, () -> tx.execute(s -> users.findAll()));
        assertThat(inB).extracting(AppUser::getUsername).containsExactly("bruno");
    }

    @Test
    void platformContextSeesNoTenantRows() {
        var none = tx.execute(s -> users.findAll());
        assertThat(none).isEmpty();
        // Sin filtro de Hibernate de por medio, la RLS sola tampoco deja ver filas de tenant en contexto de plataforma.
        Long nativeCount = tx.execute(s ->
                ((Number) em.createNativeQuery("SELECT count(*) FROM app_user").getSingleResult()).longValue());
        assertThat(nativeCount).isZero();
    }

    @Test
    void rlsBlocksNativeQueryThatBypassesHibernateFilter() {
        // Native query por el EntityManager: Hibernate ha fijado app.tenant_id = A → RLS deja ver sólo A aunque no haya WHERE.
        Long countViaEm = TenantContext.runAs(tenantA, () -> tx.execute(s ->
                ((Number) em.createNativeQuery("SELECT count(*) FROM app_user").getSingleResult()).longValue()));
        assertThat(countViaEm).isEqualTo(1L);
        // JdbcClient usa otra conexión sin app.tenant_id → RLS no deja ver nada (regla: tablas de tenant sólo por JPA).
        Long countViaJdbc = jdbc.sql("SELECT count(*) FROM app_user").query(Long.class).single();
        assertThat(countViaJdbc).isZero();
    }

    @Test
    void writingRowOfAnotherTenantIsRejectedByRls() {
        int updated = TenantContext.runAs(tenantA, () -> tx.execute(s ->
                em.createNativeQuery("UPDATE app_user SET display_name = 'hack' WHERE username = 'bruno'").executeUpdate()));
        assertThat(updated).isZero();
    }

    @Test
    void withCheckRejectsInsertingRowForAnotherTenant() {
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> tx.executeWithoutResult(s ->
                em.createNativeQuery("""
                        INSERT INTO app_user(id, tenant_id, username, email, status, display_name)
                        VALUES (:id, :tenant, 'intruso', 'intruso@b.test', 'ACTIVE', 'Intruso')
                        """)
                        .setParameter("id", UUID.randomUUID())
                        .setParameter("tenant", tenantB)
                        .executeUpdate())))
                .hasStackTraceContaining("row-level security");
    }

    @Test
    void withCheckRejectsMovingOwnRowToAnotherTenant() {
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> tx.executeWithoutResult(s ->
                em.createNativeQuery("UPDATE app_user SET tenant_id = :b WHERE username = 'ana'")
                        .setParameter("b", tenantB)
                        .executeUpdate())))
                .hasStackTraceContaining("row-level security");
    }
}
