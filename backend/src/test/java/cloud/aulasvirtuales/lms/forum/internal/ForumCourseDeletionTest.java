package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Borrar un curso arrastra su espacio, temas, mensajes y adjuntos; los assets (fila y objeto) no quedan huérfanos. */
@Import(ForumCourseDeletionTest.MemoryStorage.class)
class ForumCourseDeletionTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired InMemoryObjectStorage storage;
    @Autowired Assets assets;
    @Autowired SpaceStore spaces;
    @Autowired TopicStore topics;
    @Autowired PostStore posts;
    @Autowired AttachmentStore attachments;

    <T> T sql(TestFixtures.ProvisionedTenant t, Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    UUID attachmentAsset(TestFixtures.ProvisionedTenant t, String name) {
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        return TenantContext.runAs(t.tenantId(), () -> {
            UploadTicket ticket = assets.requestUpload(new UploadRequest(name, "image/png", bytes.length,
                    UploadRequest.Visibility.PRIVATE, AssetPurpose.FORUM_ATTACHMENT), t.adminUserId());
            storage.put(ticket.uploadUrl().substring("memory://put/".length()), "image/png", bytes);
            assets.complete(ticket.assetId());
            return ticket.assetId();
        });
    }

    UUID course(TenantApi api, String admin, String shortName) {
        return UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"" + shortName + "\",\"fullName\":\"" + shortName + "\"}"), "$.id"));
    }

    /** Espacio + tema + dos mensajes del curso; el segundo lleva el asset adjunto. */
    void forumWith(TestFixtures.ProvisionedTenant t, UUID courseId, UUID assetId) {
        SpaceView space = TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now()));
        UUID topicId = UUID.randomUUID();
        UUID root = UUID.randomUUID();
        UUID reply = UUID.randomUUID();
        TenantContext.runAs(t.tenantId(), () -> {
            topics.insert(topicId, space.id(), "GENERAL", "Tema", t.adminUserId());
            posts.insert(root, topicId, null, 0, t.adminUserId(), "Raíz");
            posts.insert(reply, topicId, root, 1, t.adminUserId(), "Con adjunto");
            attachments.insertAll(reply, List.of(assetId));
            return null;
        });
    }

    long count(TestFixtures.ProvisionedTenant t, String table) {
        return sql(t, j -> j.queryForObject("SELECT count(*) FROM " + table, Long.class));
    }

    @Test
    void deletingCourseRemovesSpaceTopicsPostsAndAttachmentAssets() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("foro-del");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        UUID doomed = course(api, admin, "DEL1");
        UUID kept = course(api, admin, "KEEP1");
        UUID doomedAsset = attachmentAsset(t, "borrar.png");
        UUID keptAsset = attachmentAsset(t, "conservar.png");
        forumWith(t, doomed, doomedAsset);
        forumWith(t, kept, keptAsset);
        assertThat(storage.count()).isEqualTo(2);

        assertThat(api.delete(admin, "/api/tenant/courses/" + doomed)).hasStatus(204);

        assertThat(count(t, "forum_space")).as("solo queda el espacio del otro curso").isEqualTo(1);
        assertThat(count(t, "forum_topic")).isEqualTo(1);
        assertThat(count(t, "forum_post")).isEqualTo(2);
        assertThat(count(t, "forum_attachment")).isEqualTo(1);
        assertThat(this.<List<UUID>>sql(t, j -> j.queryForList("SELECT id FROM asset", UUID.class)))
                .as("el asset del curso borrado no queda huérfano").containsExactly(keptAsset);
        assertThat(storage.count()).as("objeto S3 borrado tras el commit").isEqualTo(1);
    }
}
