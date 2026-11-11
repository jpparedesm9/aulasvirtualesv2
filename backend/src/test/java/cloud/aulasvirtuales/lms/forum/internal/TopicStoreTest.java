package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Actividad y lectura de los temas: la última actividad solo avanza y la lectura se fija a lo que el lector vio. */
class TopicStoreTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired SpaceStore spaces;
    @Autowired TopicStore topics;
    @Autowired PostStore posts;

    TestFixtures.ProvisionedTenant t;
    UUID spaceId;
    UUID topicId;
    UUID author;
    UUID reader;

    @BeforeEach
    void seed() {
        t = fixtures.provision("foro-topics");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        UUID courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"TS1\",\"fullName\":\"TS\"}"), "$.id"));
        author = t.adminUserId();
        reader = UUID.fromString(api.createUser(admin, "lectora"));
        spaceId = TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now())).id();
        topicId = UUID.randomUUID();
        TenantContext.runAs(t.tenantId(), () -> {
            topics.insert(topicId, spaceId, "GENERAL", "Tema", author);
            posts.insert(UUID.randomUUID(), topicId, null, 0, author, "Raíz");
        });
    }

    @Test
    void touchReplyNeverMovesLastActivityBackwards() {
        Instant future = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        tenantSql(j -> j.update("UPDATE forum_topic SET last_activity_at = ? WHERE id = ?", java.sql.Timestamp.from(future), topicId));
        TenantContext.runAs(t.tenantId(), () -> topics.touchReply(topicId, reader));
        assertThat(lastActivity()).isEqualTo(future);
        assertThat(replyCount()).isEqualTo(1);
        // y en el caso normal avanza
        Instant past = Instant.now().minus(1, ChronoUnit.HOURS);
        tenantSql(j -> j.update("UPDATE forum_topic SET last_activity_at = ? WHERE id = ?", java.sql.Timestamp.from(past), topicId));
        TenantContext.runAs(t.tenantId(), () -> topics.touchReply(topicId, reader));
        assertThat(lastActivity()).isAfter(past.plus(30, ChronoUnit.MINUTES));
    }

    @Test
    void markReadStoresWhatTheReaderSawAndKeepsTheGreatest() {
        Instant seen = Instant.now().minus(5, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
        TenantContext.runAs(t.tenantId(), () -> topics.markRead(topicId, reader, seen));
        assertThat(lastRead()).isEqualTo(seen);
        // una respuesta que confirma después de lo visto deja el tema sin leer
        TenantContext.runAs(t.tenantId(), () -> topics.touchReply(topicId, author));
        assertThat(TenantContext.runAs(t.tenantId(), () -> topics.find(spaceId, topicId, RespondFirstFilter.Scope.unrestricted(reader))).orElseThrow().unread()).isTrue();
        // una lectura con un valor anterior no retrocede la marca
        TenantContext.runAs(t.tenantId(), () -> topics.markRead(topicId, reader, seen.minusSeconds(60)));
        assertThat(lastRead()).isEqualTo(seen);
        TenantContext.runAs(t.tenantId(), () -> topics.markRead(topicId, reader, lastActivity()));
        assertThat(TenantContext.runAs(t.tenantId(), () -> topics.find(spaceId, topicId, RespondFirstFilter.Scope.unrestricted(reader))).orElseThrow().unread()).isFalse();
    }

    private Instant lastActivity() { return query("SELECT last_activity_at FROM forum_topic WHERE id = ?"); }

    private Instant lastRead() { return query("SELECT last_read_at FROM forum_read WHERE topic_id = ? AND user_id = '" + reader + "'"); }

    private int replyCount() { return tenantQuery("SELECT reply_count FROM forum_topic WHERE id = ?", Integer.class); }

    private Instant query(String sql) {
        return tenantQuery(sql, java.sql.Timestamp.class).toInstant();
    }

    private <T> T tenantQuery(String sql, Class<T> type) {
        Object[] out = new Object[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, type, topicId));
        return type.cast(out[0]);
    }

    private void tenantSql(java.util.function.Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }
}
