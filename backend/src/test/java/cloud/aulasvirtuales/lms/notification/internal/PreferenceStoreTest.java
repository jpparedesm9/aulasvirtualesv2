package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.internal.PreferenceStore.Pref;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PreferenceStoreTest extends AbstractIntegrationTest {

    @Autowired PreferenceStore store;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;

    UUID tenant;
    UUID ana;
    UUID beto;
    UUID course;
    UUID otherCourse;

    @BeforeEach
    void seed() {
        var t = fixtures.provision("pst");
        tenant = t.tenantId();
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
        course = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"P1\",\"fullName\":\"Curso P\"}"), "$.id"));
        otherCourse = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"P2\",\"fullName\":\"Curso Q\"}"), "$.id"));
    }

    <T> T inTenant(Supplier<T> action) { return TenantContext.runAs(tenant, action); }

    int rows(String where, Object... args) {
        return inTenant(() -> new TransactionTemplate(txm).execute(s ->
                jdbc.queryForObject("SELECT count(*) FROM notification_preference WHERE " + where, Integer.class, args)));
    }

    @Test
    void setTypeTwiceKeepsOneRowWithTheLastMode() {
        inTenant(() -> { store.setType(ana, "T.X", NotificationMode.NONE); return null; });
        inTenant(() -> { store.setType(ana, "T.X", NotificationMode.IN_APP); return null; });
        assertThat(rows("user_id = ? AND type = 'T.X'", ana)).isEqualTo(1);
        assertThat(inTenant(() -> store.listForUser(ana))).containsExactly(new Pref(ana, "T.X", null, NotificationMode.IN_APP));
    }

    @Test
    void setCourseTwiceKeepsOneRowWithTheLastMode() {
        inTenant(() -> { store.setCourse(ana, course, NotificationMode.NONE); return null; });
        inTenant(() -> { store.setCourse(ana, course, NotificationMode.ALL); return null; });
        assertThat(rows("user_id = ? AND course_id = ?", ana, course)).isEqualTo(1);
        assertThat(inTenant(() -> store.listForUser(ana))).containsExactly(new Pref(ana, null, course, NotificationMode.ALL));
    }

    @Test
    void concurrentSetTypeFromTwoThreadsNeitherFailsNorDuplicates() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                String type = "T.RACE" + round;
                CountDownLatch go = new CountDownLatch(1);
                List<Future<?>> fs = new ArrayList<>();
                for (NotificationMode mode : new NotificationMode[] {NotificationMode.NONE, NotificationMode.IN_APP}) {
                    fs.add(pool.submit(() -> {
                        go.await();
                        TenantContext.runAs(tenant, () -> store.setType(ana, type, mode));
                        return null;
                    }));
                }
                go.countDown();
                for (Future<?> f : fs) {
                    try { f.get(); } catch (ExecutionException e) { throw new AssertionError("setType concurrente falló en la ronda " + round, e.getCause()); }
                }
                assertThat(rows("user_id = ? AND type = ?", ana, type)).as("ronda %d", round).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentSetCourseFromTwoThreadsNeitherFailsNorDuplicates() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> fs = new ArrayList<>();
            for (NotificationMode mode : new NotificationMode[] {NotificationMode.NONE, NotificationMode.IN_APP}) {
                fs.add(pool.submit(() -> {
                    go.await();
                    TenantContext.runAs(tenant, () -> store.setCourse(ana, course, mode));
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : fs) f.get();
            assertThat(rows("user_id = ? AND course_id = ?", ana, course)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void findReturnsTypeAndCoursePrefsOfSeveralUsersInOneQuery() {
        inTenant(() -> {
            store.setType(ana, "T.X", NotificationMode.NONE);
            store.setType(ana, "T.OTRO", NotificationMode.NONE);
            store.setType(beto, "T.X", NotificationMode.IN_APP);
            store.setCourse(beto, course, NotificationMode.ALL);
            store.setCourse(beto, otherCourse, NotificationMode.NONE);
            return null;
        });
        assertThat(inTenant(() -> store.find(List.of(ana, beto), "T.X", course))).containsExactlyInAnyOrder(
                new Pref(ana, "T.X", null, NotificationMode.NONE),
                new Pref(beto, "T.X", null, NotificationMode.IN_APP),
                new Pref(beto, null, course, NotificationMode.ALL));
    }

    @Test
    void findWithoutCourseOrUsersIsSafe() {
        inTenant(() -> { store.setType(ana, "T.X", NotificationMode.NONE); store.setCourse(ana, course, NotificationMode.NONE); return null; });
        assertThat(inTenant(() -> store.find(List.of(ana), "T.X", null))).containsExactly(new Pref(ana, "T.X", null, NotificationMode.NONE));
        assertThat(inTenant(() -> store.find(List.of(), "T.X", course))).isEmpty();
    }

    @Test
    void clearRemovesOnlyThatScope() {
        inTenant(() -> {
            store.setType(ana, "T.X", NotificationMode.NONE);
            store.setCourse(ana, course, NotificationMode.NONE);
            store.clearType(ana, "T.X");
            return null;
        });
        assertThat(inTenant(() -> store.listForUser(ana))).extracting(Pref::courseId).containsExactly(course);
        inTenant(() -> { store.clearCourse(ana, course); return null; });
        assertThat(inTenant(() -> store.listForUser(ana))).isEmpty();
    }

    @Test
    void listForUserReturnsAllOfThatUserAndNoOthers() {
        inTenant(() -> {
            store.setType(ana, "T.X", NotificationMode.NONE);
            store.setCourse(ana, course, NotificationMode.IN_APP);
            store.setType(beto, "T.X", NotificationMode.ALL);
            return null;
        });
        assertThat(inTenant(() -> store.listForUser(ana))).containsExactlyInAnyOrder(
                new Pref(ana, "T.X", null, NotificationMode.NONE), new Pref(ana, null, course, NotificationMode.IN_APP));
    }

    @Test
    void anotherInstitutionNeverSeesThePrefs() {
        UUID other = fixtures.provision("psb").tenantId();
        inTenant(() -> { store.setType(ana, "T.X", NotificationMode.NONE); return null; });
        assertThat(TenantContext.runAs(other, () -> store.listForUser(ana))).isEmpty();
        assertThat(TenantContext.runAs(other, () -> store.find(List.of(ana), "T.X", null))).isEmpty();
    }
}
