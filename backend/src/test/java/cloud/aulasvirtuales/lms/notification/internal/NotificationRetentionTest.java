package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.internal.NotificationStore.NewRow;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class NotificationRetentionTest extends AbstractIntegrationTest {

    @Autowired NotificationStore store;
    @Autowired NotificationProperties props;
    @Autowired NotificationJobs jobs;
    @Autowired TestFixtures fixtures;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;

    TestFixtures.ProvisionedTenant a;
    TestFixtures.ProvisionedTenant b;
    NewRow oldA;
    NewRow freshA;
    NewRow oldB;
    NewRow freshB;

    @BeforeEach
    void seed() {
        a = fixtures.provision("reta");
        b = fixtures.provision("retb");
        oldA = seedRow(a, 100);
        freshA = seedRow(a, 1);
        oldB = seedRow(b, 100);
        freshB = seedRow(b, 1);
    }

    /** Inserta un aviso para el administrador de la institución y lo envejece {@code ageDays} días. */
    NewRow seedRow(TestFixtures.ProvisionedTenant t, int ageDays) {
        NewRow row = new NewRow(UUID.randomUUID(), t.adminUserId(), "T.X", null, null, List.of(), null, false);
        TenantContext.runAs(t.tenantId(), () -> store.insertAll(List.of(row)));
        inTenant(t, () -> jdbc.update("UPDATE notification SET created_at = now() - make_interval(days => ?) WHERE id = ?", ageDays, row.id()));
        return row;
    }

    <T> T inTenant(TestFixtures.ProvisionedTenant t, Supplier<T> action) {
        return TenantContext.runAs(t.tenantId(), () -> new TransactionTemplate(txm).execute(s -> action.get()));
    }

    List<UUID> ids(TestFixtures.ProvisionedTenant t) {
        return inTenant(t, () -> jdbc.queryForList("SELECT id FROM notification", UUID.class));
    }

    @Test
    void cleanupOnlyDeletesTheCurrentInstitutionsExpiredNotices() {
        assertThat(props.retention().toDays()).isEqualTo(90);

        assertThat(TenantContext.runAs(a.tenantId(), () -> jobs.cleanup())).isEqualTo(1);

        assertThat(ids(a)).containsExactly(freshA.id());
        assertThat(ids(b)).containsExactlyInAnyOrder(oldB.id(), freshB.id());

        assertThat(TenantContext.runAs(a.tenantId(), () -> jobs.cleanup())).as("idempotente").isZero();
    }

    @Test
    void schedulerSweepsEveryActiveInstitutionOutsideAnyTenantContext() {
        TenantLookup tenants = mock(TenantLookup.class);
        org.mockito.Mockito.when(tenants.activeTenantIds()).thenReturn(List.of(a.tenantId(), b.tenantId()));

        new NotificationScheduler(tenants, jobs).cleanup();

        assertThat(ids(a)).containsExactly(freshA.id());
        assertThat(ids(b)).containsExactly(freshB.id());
    }

    @Test
    void aFailingInstitutionDoesNotStopTheOthers() {
        TenantLookup tenants = mock(TenantLookup.class);
        org.mockito.Mockito.when(tenants.activeTenantIds()).thenReturn(List.of(a.tenantId(), b.tenantId()));
        NotificationJobs flaky = spy(new NotificationJobs(store, props));
        doThrow(new IllegalStateException("boom")).doCallRealMethod().when(flaky).cleanup();

        new NotificationScheduler(tenants, flaky).cleanup();

        assertThat(ids(a)).as("la que falló queda intacta").containsExactlyInAnyOrder(oldA.id(), freshA.id());
        assertThat(ids(b)).containsExactly(freshB.id());
    }

    @Test
    void schedulerIsOnlyARegisteredBeanWhenSchedulingIsEnabled() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(TenantLookup.class, () -> mock(TenantLookup.class))
                .withBean(NotificationJobs.class, () -> mock(NotificationJobs.class))
                .withUserConfiguration(NotificationScheduler.class);
        runner.withPropertyValues("app.scheduling.enabled=false").run(ctx -> assertThat(ctx).doesNotHaveBean(NotificationScheduler.class));
        runner.run(ctx -> assertThat(ctx).hasSingleBean(NotificationScheduler.class));
    }
}
