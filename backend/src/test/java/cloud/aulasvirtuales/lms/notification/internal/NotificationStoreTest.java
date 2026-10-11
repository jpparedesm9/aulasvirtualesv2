package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.internal.NotificationStore.NewRow;
import cloud.aulasvirtuales.lms.notification.internal.NotificationStore.Row;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class NotificationStoreTest extends AbstractIntegrationTest {

    @Autowired NotificationStore store;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;

    TestFixtures.ProvisionedTenant t;
    UUID tenant;
    UUID ana;
    UUID beto;
    UUID course;

    @BeforeEach
    void seed() {
        t = fixtures.provision("nst");
        tenant = t.tenantId();
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
        course = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"N1\",\"fullName\":\"Curso N\"}"), "$.id"));
    }

    <T> T inTenant(UUID id, Supplier<T> action) { return TenantContext.runAs(id, action); }

    void inTenant(UUID id, Runnable action) { TenantContext.runAs(id, action); }

    /** SQL directo con la RLS aplicada (el rol de la app no ve filas sin app.tenant_id). */
    <T> T sql(Supplier<T> action) {
        return TenantContext.runAs(tenant, () -> new TransactionTemplate(txm).execute(s -> action.get()));
    }

    NewRow row(UUID user, String type) { return new NewRow(UUID.randomUUID(), user, type, null, null, List.of(), null, false); }

    List<Row> listAll(UUID user, int limit, Cursor after, boolean unreadOnly) { return inTenant(tenant, () -> store.list(user, limit, after, unreadOnly)); }

    @Test
    void insertsAndMapsEveryColumn() {
        UUID id = UUID.randomUUID();
        inTenant(tenant, () -> store.insertAll(List.of(new NewRow(id, ana, "T.X", course, t.adminUserId(), List.of("a", "ñ \"b\""), "/cursos/1", false))));
        Row r = listAll(ana, 10, null, false).getFirst();
        assertThat(r.id()).isEqualTo(id);
        assertThat(r.type()).isEqualTo("T.X");
        assertThat(r.courseId()).isEqualTo(course);
        assertThat(r.actorId()).isEqualTo(t.adminUserId());
        assertThat(r.params()).containsExactly("a", "ñ \"b\"");
        assertThat(r.link()).isEqualTo("/cursos/1");
        assertThat(r.createdAt()).isNotNull();
        assertThat(r.readAt()).isNull();
    }

    @Test
    void insertsThreeThousandRowsInOneCall() {
        List<NewRow> rows = new ArrayList<>();
        for (int i = 0; i < 3000; i++) rows.add(new NewRow(UUID.randomUUID(), ana, "T.BULK", i == 0 ? course : null, null, List.of("n" + i), "/x/" + i, i % 2 == 0));
        inTenant(tenant, () -> store.insertAll(rows));
        assertThat(inTenant(tenant, () -> store.unreadCount(ana, 10_000))).isEqualTo(3000);
        assertThat(sql(() -> jdbc.queryForObject("SELECT count(*) FROM notification WHERE user_id = ? AND email_requested_at IS NOT NULL", Integer.class, ana))).isEqualTo(1500);
        Row sample = listAll(ana, 5000, null, false).stream().filter(r -> r.id().equals(rows.get(7).id())).findFirst().orElseThrow();
        assertThat(sample.params()).containsExactly("n7");
        assertThat(sample.link()).isEqualTo("/x/7");
        assertThat(sample.courseId()).isNull();
    }

    @Test
    void emptyBatchIsANoOp() {
        inTenant(tenant, () -> store.insertAll(List.of()));
        assertThat(listAll(ana, 10, null, false)).isEmpty();
    }

    @Test
    void listOrdersByCreatedAtThenIdDescAndKeysetPagingWalksTiesWithoutRepeatsOrGaps() {
        // un solo lote = una transacción = el mismo now(): las tres filas empatan en created_at
        List<NewRow> rows = List.of(row(ana, "T"), row(ana, "T"), row(ana, "T"));
        inTenant(tenant, () -> store.insertAll(rows));
        List<UUID> expected = rows.stream().map(NewRow::id).sorted(java.util.Comparator.comparing(UUID::toString).reversed()).toList();  // uuid de Postgres: bytes, no longs con signo
        List<Row> all = listAll(ana, 10, null, false);
        assertThat(all.stream().map(Row::createdAt).distinct()).hasSize(1);
        assertThat(all.stream().map(Row::id)).containsExactlyElementsOf(expected);

        List<UUID> walked = new ArrayList<>();
        Cursor cursor = null;
        for (int i = 0; i < 5; i++) {
            List<Row> page = listAll(ana, 1, cursor, false);
            if (page.isEmpty()) break;
            walked.add(page.getFirst().id());
            cursor = new Cursor(page.getFirst().createdAt(), page.getFirst().id());
        }
        assertThat(walked).containsExactlyElementsOf(expected);
    }

    @Test
    void keysetKeepsMicrosecondPrecisionAcrossDistinctTimestamps() {
        UUID older = UUID.randomUUID();
        UUID newer = UUID.randomUUID();
        inTenant(tenant, () -> store.insertAll(List.of(new NewRow(older, ana, "T", null, null, List.of(), null, false),
                new NewRow(newer, ana, "T", null, null, List.of(), null, false))));
        sql(() -> jdbc.update("UPDATE notification SET created_at = timestamptz '2026-01-01 10:00:00.000001+00' WHERE id = ?", older));
        sql(() -> jdbc.update("UPDATE notification SET created_at = timestamptz '2026-01-01 10:00:00.000002+00' WHERE id = ?", newer));
        List<Row> first = listAll(ana, 1, null, false);
        assertThat(first.getFirst().id()).isEqualTo(newer);
        assertThat(first.getFirst().createdAt()).isEqualTo(Instant.parse("2026-01-01T10:00:00.000002Z"));
        Cursor after = Cursor.decode(new Cursor(first.getFirst().createdAt(), first.getFirst().id()).encode());
        assertThat(listAll(ana, 10, after, false)).extracting(Row::id).containsExactly(older);
    }

    @Test
    void unreadOnlyFiltersReadOnes() {
        List<NewRow> rows = List.of(row(ana, "T"), row(ana, "T"));
        inTenant(tenant, () -> store.insertAll(rows));
        inTenant(tenant, () -> store.markRead(ana, rows.getFirst().id()));
        assertThat(listAll(ana, 10, null, true)).extracting(Row::id).containsExactly(rows.get(1).id());
        assertThat(listAll(ana, 10, null, false)).hasSize(2);
    }

    @Test
    void listOnlyReturnsTheUsersOwnNotices() {
        inTenant(tenant, () -> store.insertAll(List.of(row(ana, "T"), row(beto, "T"))));
        assertThat(listAll(ana, 10, null, false)).hasSize(1);
    }

    @Test
    void unreadCountIsCappedAndIgnoresReadOnes() {
        List<NewRow> rows = List.of(row(ana, "T"), row(ana, "T"), row(ana, "T"), row(ana, "T"), row(ana, "T"), row(beto, "T"));
        inTenant(tenant, () -> store.insertAll(rows));
        assertThat(inTenant(tenant, () -> store.unreadCount(ana, 2))).isEqualTo(2);
        assertThat(inTenant(tenant, () -> store.unreadCount(ana, 99))).isEqualTo(5);
        inTenant(tenant, () -> store.markRead(ana, rows.getFirst().id()));
        assertThat(inTenant(tenant, () -> store.unreadCount(ana, 99))).isEqualTo(4);
    }

    @Test
    void markReadIsIdempotentAndKeepsTheFirstReadAt() {
        NewRow n = row(ana, "T");
        inTenant(tenant, () -> store.insertAll(List.of(n)));
        assertThat(inTenant(tenant, () -> store.markRead(ana, n.id()))).isTrue();
        Instant first = listAll(ana, 1, null, false).getFirst().readAt();
        assertThat(first).isNotNull();
        assertThat(inTenant(tenant, () -> store.markRead(ana, n.id()))).as("ya leído, sigue siendo suyo").isTrue();
        assertThat(listAll(ana, 1, null, false).getFirst().readAt()).isEqualTo(first);
    }

    @Test
    void markReadOfSomeoneElsesNoticeOrUnknownIdReturnsFalseAndChangesNothing() {
        NewRow n = row(beto, "T");
        inTenant(tenant, () -> store.insertAll(List.of(n)));
        assertThat(inTenant(tenant, () -> store.markRead(ana, n.id()))).isFalse();
        assertThat(inTenant(tenant, () -> store.markRead(ana, UUID.randomUUID()))).isFalse();
        assertThat(listAll(beto, 1, null, false).getFirst().readAt()).isNull();
    }

    @Test
    void markAllReadOnlyTouchesTheUsersUnreadNotices() {
        inTenant(tenant, () -> store.insertAll(List.of(row(ana, "T"), row(ana, "T"), row(beto, "T"))));
        assertThat(inTenant(tenant, () -> store.markAllRead(ana))).isEqualTo(2);
        assertThat(inTenant(tenant, () -> store.markAllRead(ana))).isZero();
        assertThat(inTenant(tenant, () -> store.unreadCount(ana, 9))).isZero();
        assertThat(inTenant(tenant, () -> store.unreadCount(beto, 9))).isEqualTo(1);
    }

    @Test
    void emailRequestedStampsEmailRequestedAt() {
        NewRow withMail = new NewRow(UUID.randomUUID(), ana, "T", null, null, List.of(), null, true);
        NewRow without = row(ana, "T");
        inTenant(tenant, () -> store.insertAll(List.of(withMail, without)));
        assertThat(sql(() -> jdbc.queryForObject("SELECT email_requested_at IS NOT NULL FROM notification WHERE id = ?", Boolean.class, withMail.id()))).isTrue();
        assertThat(sql(() -> jdbc.queryForObject("SELECT email_requested_at IS NULL FROM notification WHERE id = ?", Boolean.class, without.id()))).isTrue();
    }

    @Test
    void deleteOlderThanOnlyRemovesEarlierNotices() {
        NewRow old = row(ana, "T");
        NewRow fresh = row(ana, "T");
        inTenant(tenant, () -> store.insertAll(List.of(old, fresh)));
        sql(() -> jdbc.update("UPDATE notification SET created_at = now() - interval '100 days' WHERE id = ?", old.id()));
        assertThat(inTenant(tenant, () -> store.deleteOlderThan(Instant.now().minusSeconds(86400L * 90)))).isEqualTo(1);
        assertThat(listAll(ana, 10, null, false)).extracting(Row::id).containsExactly(fresh.id());
    }

    @Test
    void anotherInstitutionNeverSeesTheNotices() {
        UUID other = fixtures.provision("nsb").tenantId();
        NewRow n = row(ana, "T");
        inTenant(tenant, () -> store.insertAll(List.of(n)));
        assertThat(inTenant(other, () -> store.list(ana, 10, null, false))).isEmpty();
        assertThat(inTenant(other, () -> store.unreadCount(ana, 9))).isZero();
        assertThat(inTenant(other, () -> store.markRead(ana, n.id()))).isFalse();
        assertThat(inTenant(other, () -> store.markAllRead(ana))).isZero();
        assertThat(inTenant(other, () -> store.deleteOlderThan(Instant.now().plusSeconds(60)))).isZero();
        assertThat(listAll(ana, 10, null, false)).hasSize(1);
    }
}
