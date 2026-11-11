package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Almacenes de mensajes y adjuntos: orden estable {@code (created_at, id)} y adjuntos insertados en lote. */
class PostStoreTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager txManager;
    @Autowired SpaceStore spaces;
    @Autowired TopicStore topics;
    @Autowired PostStore posts;
    @Autowired AttachmentStore attachments;

    TestFixtures.ProvisionedTenant t;
    UUID topicId;
    UUID author;

    @BeforeEach
    void seed() {
        t = fixtures.provision("foro-store");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        UUID courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PS1\",\"fullName\":\"PS\"}"), "$.id"));
        author = t.adminUserId();
        SpaceView space = TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now()));
        topicId = UUID.randomUUID();
        inTx(() -> topics.insert(topicId, space.id(), "GENERAL", "Tema", author));
    }

    @Test
    void pageOrdersByCreatedAtThenIdAndWalksWithCursor() {
        UUID root = UUID.randomUUID();
        List<UUID> sameInstant = new ArrayList<>();
        inTx(() -> {
            posts.insert(root, topicId, null, 0, author, "Raíz");
            for (int i = 0; i < 4; i++) {                       // misma transacción ⇒ mismo now(): desempata el id
                UUID id = UUID.randomUUID();
                sameInstant.add(id);
                posts.insert(id, topicId, root, 1, author, "Respuesta " + i);
            }
        });
        UUID later = UUID.randomUUID();
        inTx(() -> posts.insert(later, topicId, root, 1, author, "Más tarde"));
        tenantSql(j -> j.update("UPDATE forum_post SET created_at = created_at - interval '1 minute' WHERE id = ?", root));

        List<UUID> expected = new ArrayList<>();
        expected.add(root);
        expected.addAll(sameInstant.stream().sorted(Comparator.comparing(UUID::toString)).toList());
        expected.add(later);

        assertThat(TenantContext.runAs(t.tenantId(), () -> posts.page(topicId, RespondFirstFilter.Scope.unrestricted(author), null, 50)).stream().map(PostStore.Row::id))
                .containsExactlyElementsOf(expected);

        List<UUID> walked = new ArrayList<>();
        ForumCursor.Post cursor = null;
        for (int i = 0; i < 10; i++) {
            ForumCursor.Post after = cursor;
            List<PostStore.Row> page = TenantContext.runAs(t.tenantId(), () -> posts.page(topicId, RespondFirstFilter.Scope.unrestricted(author), after, 2));
            page.forEach(r -> walked.add(r.id()));
            if (page.size() < 2) break;
            PostStore.Row last = page.getLast();
            cursor = ForumCursor.Post.decode(new ForumCursor.Post(last.createdAt(), last.id()).encode());   // como viaja al cliente
        }
        assertThat(walked).containsExactlyElementsOf(expected);
    }

    @Test
    void newestFirstPagesLevel1DescendingWithRootAndChildrenApart() {
        UUID root = UUID.randomUUID();
        UUID oldest = UUID.randomUUID();
        UUID middle = UUID.randomUUID();
        UUID newest = UUID.randomUUID();
        UUID nested = UUID.randomUUID();
        inTx(() -> posts.insert(root, topicId, null, 0, author, "Raíz"));
        inTx(() -> posts.insert(oldest, topicId, root, 1, author, "Vieja"));
        inTx(() -> posts.insert(middle, topicId, root, 1, author, "Media"));
        inTx(() -> posts.insert(newest, topicId, root, 1, author, "Nueva"));
        inTx(() -> posts.insert(nested, topicId, oldest, 2, author, "Anidada"));
        RespondFirstFilter.Scope scope = RespondFirstFilter.Scope.unrestricted(author);

        assertThat(TenantContext.runAs(t.tenantId(), () -> posts.root(topicId, scope)).map(PostStore.Row::id)).contains(root);
        List<PostStore.Row> first = TenantContext.runAs(t.tenantId(), () -> posts.pageNewestFirst(topicId, scope, null, 2));
        assertThat(first.stream().map(PostStore.Row::id)).containsExactly(newest, middle);
        PostStore.Row last = first.getLast();
        ForumCursor.Post cursor = ForumCursor.Post.decode(new ForumCursor.Post(last.createdAt(), last.id()).encode());
        assertThat(TenantContext.runAs(t.tenantId(), () -> posts.pageNewestFirst(topicId, scope, cursor, 2)).stream().map(PostStore.Row::id))
                .containsExactly(oldest);
        assertThat(TenantContext.runAs(t.tenantId(), () -> posts.childrenOf(topicId, scope, List.of(oldest, middle))).stream().map(PostStore.Row::id))
                .containsExactly(nested);
    }

    @Test
    void attachmentsAreInsertedInBatchAndReadPerPost() {
        UUID root = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        List<UUID> assetIds = List.of(asset(), asset(), asset());
        UUID single = asset();
        inTx(() -> {
            posts.insert(root, topicId, null, 0, author, "Raíz");
            posts.insert(other, topicId, root, 1, author, "Respuesta");
            attachments.insertAll(root, assetIds);
            attachments.insertAll(other, List.of(single));
            attachments.insertAll(other, List.of());   // nada que insertar
        });
        Map<UUID, List<UUID>> byPost = TenantContext.runAs(t.tenantId(), () -> attachments.byPosts(List.of(root, other, UUID.randomUUID())));
        assertThat(byPost.get(root)).containsExactlyInAnyOrderElementsOf(assetIds);
        assertThat(byPost.get(other)).containsExactly(single);
        assertThat(byPost).hasSize(2);
        assertThat(TenantContext.runAs(t.tenantId(), () -> attachments.alreadyAttached(List.of(single, UUID.randomUUID()))))
                .containsExactly(single);
    }

    // ---- utilidades

    private UUID asset() {
        UUID id = UUID.randomUUID();
        tenantSql(j -> j.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose, owner_user_id)
                VALUES (?, ?, ?, 'image/png', 10, 'a.png', 'PRIVATE', 'READY', 'FORUM_ATTACHMENT', ?)""",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + id, author));
        return id;
    }

    private void inTx(Runnable work) {
        TenantContext.runAs(t.tenantId(), () -> new TransactionTemplate(txManager).executeWithoutResult(s -> work.run()));
    }

    private void tenantSql(java.util.function.Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }
}
