package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Temas, mensajes y marca de lectura del muro (spec §6): crear, listar, abrir y responder. */
class ForumTopicsFlowTest extends ForumFlowSupport {

    @Test
    void studentCreatesTopicAndSeesItInWall() {
        UUID image = attachment(studentId, "foto.png");
        var r = createTopic(student, "QUESTIONS", "¿Cómo se entrega?", "Tengo una **duda** con la tarea", List.of(image));
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.topic.title")).isEqualTo("¿Cómo se entrega?");
        assertThat(TenantApi.<String>json(r, "$.topic.category")).isEqualTo("QUESTIONS");
        assertThat(TenantApi.<String>json(r, "$.topic.author.id")).isEqualTo(studentId.toString());
        assertThat(TenantApi.<String>json(r, "$.topic.author.name")).isEqualTo("Usuario alumna");
        assertThat(TenantApi.<Integer>json(r, "$.posts.length()")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(r, "$.posts[0].depth")).isZero();
        assertThat(TenantApi.<String>json(r, "$.posts[0].body")).isEqualTo("Tengo una **duda** con la tarea");
        assertThat(TenantApi.<String>json(r, "$.posts[0].attachments[0].assetId")).isEqualTo(image.toString());
        assertThat(TenantApi.<String>json(r, "$.posts[0].attachments[0].contentType")).isEqualTo("image/png");
        assertThat(TenantApi.<String>json(r, "$.posts[0].attachments[0].url")).contains("inline");
        assertThat(TenantApi.<Boolean>json(r, "$.posts[0].canEdit")).isTrue();
        assertThat(TenantApi.<Boolean>json(r, "$.posts[0].canDelete")).isTrue();
        String topicId = TenantApi.json(r, "$.topic.id");

        var wall = listTopics(student2, "");
        assertThat(wall).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(wall, "$.items[*].id")).containsExactly(topicId);
        assertThat(TenantApi.<String>json(wall, "$.items[0].excerpt")).isEqualTo("Tengo una **duda** con la tarea");
        assertThat(TenantApi.<Integer>json(wall, "$.items[0].replyCount")).isZero();
        assertThat(TenantApi.<Boolean>json(wall, "$.items[0].pinned")).isFalse();
        assertThat(TenantApi.<Boolean>json(wall, "$.items[0].closed")).isFalse();
        assertThat(TenantApi.<Integer>json(wall, "$.items[0].reactions.LIKE")).isZero();
        assertThat(TenantApi.<Object>json(wall, "$.nextCursor")).isNull();
        // el filtro por categoría
        assertThat(TenantApi.<List<String>>json(listTopics(student2, "?category=QUESTIONS"), "$.items[*].id")).containsExactly(topicId);
        assertThat(TenantApi.<List<String>>json(listTopics(student2, "?category=GENERAL"), "$.items")).isEmpty();
        assertThat(listTopics(student2, "?category=NOPE")).hasStatus(422);
        // la otra alumna no puede editar ni borrar lo ajeno; la docente (moderadora) sí puede borrar
        var opened = openTopic(student2, topicId);
        assertThat(TenantApi.<Boolean>json(opened, "$.posts[0].canEdit")).isFalse();
        assertThat(TenantApi.<Boolean>json(opened, "$.posts[0].canDelete")).isFalse();
        assertThat(TenantApi.<Boolean>json(openTopic(teacher, topicId), "$.posts[0].canDelete")).isTrue();
    }

    @Test
    void wallSummaryCarriesLastParticipantsAndRootImageThumbnail() {
        UUID image = attachment(studentId, "foto.png");
        UUID pdf = attachment(t.tenantId(), studentId, "guia.pdf", "application/pdf", true);
        String withImage = TenantApi.json(createTopic(student, "GENERAL", "Con foto", "Miren", List.of(pdf, image)), "$.topic.id");
        String plain = topic(student, "GENERAL", "Sin foto");
        String root = rootPost(student, withImage);
        // comentan la otra alumna, la docente y otra vez la otra alumna: los últimos en comentar, sin repetir, la más reciente primero
        replyOk(student2, withImage, root, "Primera");
        replyOk(teacher, withImage, root, "Segunda");
        replyOk(student2, withImage, root, "Tercera");

        var wall = listTopics(student, "");
        assertThat(wall).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(wall, "$.items[?(@.id=='" + withImage + "')].participants[*].id"))
                .containsExactly(student2Id.toString(), teacherId.toString());
        assertThat(TenantApi.<List<String>>json(wall, "$.items[?(@.id=='" + withImage + "')].participants[*].name"))
                .containsExactly("Usuario alumno2", "Usuario profe");
        assertThat(TenantApi.<List<Object>>json(wall, "$.items[?(@.id=='" + plain + "')].participants")).containsExactly(List.of());
        // la miniatura es la primera imagen del mensaje raíz (el PDF no cuenta); sin imagen, nula
        assertThat((String) wallField(student, withImage, "thumbnail")).contains("inline");
        assertThat(wallField(student, plain, "thumbnail")).isNull();
    }

    @Test
    void invalidContentIs422() {
        assertThat(createTopic(student, "GENERAL", "", "Cuerpo", List.of())).hasStatus(422);
        assertThat(createTopic(student, "GENERAL", "Título", "", List.of())).hasStatus(422);
        assertThat(createTopic(student, "GENERAL", "Título", "![img](https://x.test/a.png)", List.of())).hasStatus(422);
        assertThat(createTopic(student, "OTRA", "Título", "Cuerpo", List.of())).hasStatus(422);
    }

    @Test
    void announcementsRequiresAnnounceCapability() {
        assertThat(createTopic(student, "ANNOUNCEMENTS", "Aviso", "No puedo", List.of())).hasStatus(403);
        assertThat(notificationTypes(student2)).doesNotContain("forum.announcement");

        assertThat(createTopic(teacher, "ANNOUNCEMENTS", "Examen el lunes", "Repasad el tema 3", List.of())).hasStatus(201);
        assertThat(notificationTypes(student)).containsExactly("forum.announcement");
        assertThat(notificationTypes(student2)).containsExactly("forum.announcement");
        assertThat(notificationTypes(teacher)).doesNotContain("forum.announcement");   // nunca a quien publica
    }

    @Test
    void listOrdersPinnedThenLastActivity() {
        String a = topic(student, "GENERAL", "A");
        String b = topic(student, "GENERAL", "B");
        String c = topic(student, "GENERAL", "C");
        String d = topic(student, "GENERAL", "D");
        // fijados: B hace 1 h y D hace 2 h; el orden entre fijados es pinned_at DESC aunque D tenga actividad más reciente
        tenantSql(j -> {
            j.update("UPDATE forum_topic SET pinned_at = now() - interval '1 hour' WHERE id = ?::uuid", b);
            j.update("UPDATE forum_topic SET pinned_at = now() - interval '2 hours' WHERE id = ?::uuid", d);
        });
        replyOk(student2, a, rootPost(student2, a), "Respuesta que reactiva A");

        var wall = listTopics(student, "");
        assertThat(TenantApi.<List<String>>json(wall, "$.items[*].id")).containsExactly(b, d, a, c);
        assertThat(TenantApi.<List<Boolean>>json(wall, "$.items[*].pinned")).containsExactly(true, true, false, false);
        assertThat(TenantApi.<Integer>json(wall, "$.items[2].replyCount")).isEqualTo(1);
    }

    @Test
    void cursorWalksAllPagesWithoutRepeats() {
        String a = topic(student, "GENERAL", "A");
        String b = topic(student, "GENERAL", "B");
        String c = topic(student, "GENERAL", "C");
        tenantSql(j -> j.update("UPDATE forum_topic SET pinned_at = now() WHERE id = ?::uuid", a));

        List<String> seen = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 10; page++) {
            var r = listTopics(student, "?limit=1" + (cursor == null ? "" : "&cursor=" + cursor));
            assertThat(r).hasStatusOk();
            seen.addAll(TenantApi.<List<String>>json(r, "$.items[*].id"));
            cursor = TenantApi.json(r, "$.nextCursor");
            if (cursor == null) break;
        }
        assertThat(seen).containsExactly(a, c, b);

        // los comentarios del tema se paginan del más nuevo al más viejo; la raíz va en la primera página
        String root = rootPost(student, b);
        String r1 = replyOk(student2, b, root, "Uno");
        String r2 = replyOk(student2, b, root, "Dos");
        List<String> posts = new ArrayList<>();
        String postCursor = null;
        for (int page = 0; page < 10; page++) {
            var r = api.get(student, forum() + "/topics/" + b + "?limit=1" + (postCursor == null ? "" : "&cursor=" + postCursor));
            assertThat(r).hasStatusOk();
            posts.addAll(TenantApi.<List<String>>json(r, "$.posts[*].id"));
            postCursor = TenantApi.json(r, "$.nextCursor");
            if (postCursor == null) break;
        }
        assertThat(posts).containsExactly(root, r2, r1);
    }

    @Test
    void manipulatedCursorIs422NotFiveHundred() {
        String topicId = topic(student, "GENERAL", "A");
        String year0 = topicCursor(Instant.parse("0000-06-01T00:00:00Z"));
        String year10000 = topicCursor(Instant.parse("+10000-01-01T00:00:00Z"));
        for (String bad : List.of(year0, year10000, "@@no-base64@@", b64("basura"), b64("T||x|y"))) {
            assertThat(listTopics(student, "?cursor=" + bad)).hasStatus(422);
            assertThat(api.get(student, forum() + "/topics/" + topicId + "?cursor=" + bad)).hasStatus(422);
        }
        assertThat(api.get(student, forum() + "/topics/" + topicId + "?cursor="
                + b64("P|" + micros(Instant.parse("+10000-01-01T00:00:00Z")) + "|" + UUID.randomUUID()))).hasStatus(422);
    }

    @Test
    void unreadFlagFlipsAfterOpeningAndBackOnNewReply() {
        String topicId = topic(student, "GENERAL", "Tema");
        assertThat(wallField(student2, topicId, "unread")).isEqualTo(true);
        assertThat(openTopic(student2, topicId)).hasStatusOk();
        assertThat(wallField(student2, topicId, "unread")).isEqualTo(false);

        replyOk(teacher, topicId, rootPost(teacher, topicId), "Respuesta de la docente");
        assertThat(wallField(student2, topicId, "unread")).isEqualTo(true);
        assertThat(TenantApi.<Boolean>json(openTopic(student2, topicId), "$.topic.unread")).isFalse();
        assertThat(wallField(student2, topicId, "unread")).isEqualTo(false);
    }

    @Test
    void ownLastActivityIsNotUnread() {
        String topicId = topic(student, "GENERAL", "Mío");
        assertThat(wallField(student, topicId, "unread")).isEqualTo(false);   // nunca lo abrió, pero la última actividad es suya

        replyOk(teacher, topicId, rootPost(teacher, topicId), "Hola");
        assertThat(wallField(student, topicId, "unread")).isEqualTo(true);
        assertThat(wallField(teacher, topicId, "unread")).isEqualTo(false);
    }

    @Test
    void replyNestingStopsAtDepthTwo() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        var first = reply(student2, topicId, root, "Nivel 1", List.of());
        assertThat(first).hasStatus(201);
        assertThat(TenantApi.<Integer>json(first, "$.depth")).isEqualTo(1);
        assertThat(TenantApi.<String>json(first, "$.parentId")).isEqualTo(root);
        String level1 = TenantApi.json(first, "$.id");

        var second = reply(student, topicId, level1, "Nivel 2", List.of());
        assertThat(second).hasStatus(201);
        assertThat(TenantApi.<Integer>json(second, "$.depth")).isEqualTo(2);
        String level2 = TenantApi.json(second, "$.id");

        assertThat(reply(student2, topicId, level2, "Nivel 3", List.of())).hasStatus(422);
        assertThat(reply(student2, topicId, null, "Sin padre", List.of())).hasStatus(422);
        assertThat(reply(student2, topicId, root, "", List.of())).hasStatus(422);
        assertThat(wallField(student, topicId, "replyCount")).isEqualTo(2);
    }

    @Test
    void replyParentMustBelongToTopic() {
        String one = topic(student, "GENERAL", "Uno");
        String two = topic(student, "GENERAL", "Dos");
        assertThat(reply(student2, one, rootPost(student2, two), "Cruzada", List.of())).hasStatus(422);
        assertThat(reply(student2, one, UUID.randomUUID().toString(), "Inexistente", List.of())).hasStatus(422);
        assertThat(reply(student2, UUID.randomUUID().toString(), rootPost(student2, two), "Tema inexistente", List.of())).hasStatus(404);
    }

    @Test
    void closedTopicRejectsReply409() {
        String topicId = topic(student, "GENERAL", "Cerrado");
        String root = rootPost(student, topicId);
        tenantSql(j -> j.update("UPDATE forum_topic SET closed_at = now(), closed_by = ? WHERE id = ?::uuid", teacherId, topicId));
        var r = reply(student2, topicId, root, "Tarde", List.of());
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
        assertThat(wallField(student, topicId, "closed")).isEqualTo(true);
        assertThat(wallField(student, topicId, "replyCount")).isEqualTo(0);
    }

    @Test
    void replyNotifiesParentAuthorOnly() {
        String topicId = topic(student, "GENERAL", "Pregunta");
        String level1 = replyOk(student2, topicId, rootPost(student2, topicId), "Respuesta");
        assertThat(notificationTypes(student)).containsExactly("forum.reply");
        assertThat(notificationTypes(student2)).isEmpty();

        replyOk(teacher, topicId, level1, "Matiz de la docente");
        assertThat(notificationTypes(student2)).containsExactly("forum.reply");
        assertThat(notificationTypes(student)).containsExactly("forum.reply");   // la autora del tema no recibe la de nivel 2

        replyOk(student2, topicId, level1, "Me respondo a mí");                    // nunca a quien actúa
        assertThat(notificationTypes(student2)).containsExactly("forum.reply");
    }

    @Test
    void deletedAuthorShowsNullAuthor() {
        String topicId = topic(student2, "GENERAL", "Huérfano");
        replyOk(student2, topicId, rootPost(student2, topicId), "Y respondo");
        tenantSql(j -> j.update("DELETE FROM app_user WHERE id = ?", student2Id));

        var wall = listTopics(student, "");
        assertThat(wall).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(wall, "$.items[?(@.id=='" + topicId + "')].author")).containsExactly((Object) null);
        assertThat(wallField(student, topicId, "unread")).isEqualTo(true);
        var opened = openTopic(student, topicId);
        assertThat(opened).hasStatusOk();
        assertThat(TenantApi.<Object>json(opened, "$.topic.author")).isNull();
        assertThat(TenantApi.<List<Object>>json(opened, "$.posts[*].author")).containsExactly(null, null);
        // responder a un mensaje sin autor no avisa a nadie ni falla
        assertThat(reply(student, topicId, TenantApi.json(opened, "$.posts[1].id"), "Respondo al huérfano", List.of())).hasStatus(201);
    }

    @Test
    void hiddenRootDoesNotLeakToOtherStudents() {
        UUID file = attachment(studentId, "secreto.png");
        var created = createTopic(student, "GENERAL", "Oculto", "Contenido sensible", List.of(file));
        String topicId = TenantApi.json(created, "$.topic.id");
        String root = TenantApi.json(created, "$.posts[0].id");
        replyOk(student2, topicId, root, "Respuesta visible");
        tenantSql(j -> {
            j.update("UPDATE forum_post SET hidden_at = now(), hidden_by = ? WHERE id = ?::uuid", teacherId, root);
            j.update("INSERT INTO forum_reaction(post_id, user_id, tenant_id, kind) VALUES (?::uuid, ?, ?, 'LIKE')", root, student2Id, t.tenantId());
        });

        assertThat(wallField(student2, topicId, "excerpt")).isNull();
        assertThat(wallField(student2, topicId, "reactions.LIKE")).isEqualTo(0);
        var other = openTopic(student2, topicId);
        assertThat(TenantApi.<Boolean>json(other, "$.posts[0].hidden")).isTrue();
        assertThat(TenantApi.<Object>json(other, "$.posts[0].body")).isNull();
        assertThat(TenantApi.<List<Object>>json(other, "$.posts[0].attachments")).isEmpty();
        assertThat(TenantApi.<Object>json(other, "$.posts[0].reactions.mine")).isNull();
        assertThat(TenantApi.<java.util.Map<String, Object>>json(other, "$.posts[0].reactions.counts")).isEmpty();
        assertThat(TenantApi.<String>json(other, "$.posts[1].body")).isEqualTo("Respuesta visible");

        // la autora y la moderadora sí ven el contenido
        assertThat(TenantApi.<String>json(openTopic(student, topicId), "$.posts[0].body")).isEqualTo("Contenido sensible");
        var mod = openTopic(teacher, topicId);
        assertThat(TenantApi.<String>json(mod, "$.posts[0].body")).isEqualTo("Contenido sensible");
        assertThat(TenantApi.<Integer>json(mod, "$.posts[0].attachments.length()")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(mod, "$.posts[0].reactions.counts.LIKE")).isEqualTo(1);
        assertThat(wallField(teacher, topicId, "excerpt")).isEqualTo("Contenido sensible");
        assertThat(wallField(teacher, topicId, "reactions.LIKE")).isEqualTo(1);
    }

    @Test
    void attachmentOfAnotherUserIs422() {
        UUID others = attachment(student2Id, "ajeno.png");
        assertAttachmentRejected(createTopic(student, "GENERAL", "T", "B", List.of(others)));
        assertThat(TenantApi.<List<Object>>json(listTopics(student, ""), "$.items")).isEmpty();
    }

    @Test
    void attachmentPendingIs422() {
        UUID pending = attachment(t.tenantId(), studentId, "a.png", "image/png", false);
        assertAttachmentRejected(createTopic(student, "GENERAL", "T", "B", List.of(pending)));
        UUID wrongPurpose = attachment(t.tenantId(), studentId, "a.pdf", "application/pdf", true, AssetPurpose.COURSE_MATERIAL);
        assertAttachmentRejected(createTopic(student, "GENERAL", "T", "B", List.of(wrongPurpose)));
        assertAttachmentRejected(createTopic(student, "GENERAL", "T", "B", List.of(UUID.randomUUID())));
    }

    @Test
    void attachmentReusedInSecondPostIs422() {
        UUID file = attachment(studentId, "una.png");
        assertThat(createTopic(student, "GENERAL", "Primero", "B", List.of(file))).hasStatus(201);
        assertAttachmentRejected(createTopic(student, "GENERAL", "Segundo", "B", List.of(file)));
        String topicId = TenantApi.json(listTopics(student, ""), "$.items[0].id");
        assertAttachmentRejected(reply(student, topicId, rootPost(student, topicId), "Otra vez", List.of(file)));
        UUID fresh = attachment(studentId, "dos.png");
        assertAttachmentRejected(createTopic(student, "GENERAL", "Duplicado", "B", List.of(fresh, fresh)));
        // y una respuesta con un adjunto nuevo funciona (PDF: se sirve como descarga, no en línea)
        UUID pdf = attachment(t.tenantId(), studentId, "doc.pdf", "application/pdf", true);
        var ok = reply(student, topicId, rootPost(student, topicId), "Con PDF", List.of(pdf));
        assertThat(ok).hasStatus(201);
        assertThat(TenantApi.<String>json(ok, "$.attachments[0].url")).contains("attachment");
        assertThat(TenantApi.<String>json(ok, "$.attachments[0].filename")).isEqualTo("doc.pdf");
    }

    @Test
    void attachmentOfOtherTenantIs422() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("foro-otra");
        UUID foreign = attachment(other.tenantId(), other.adminUserId(), "fuera.png", "image/png", true);
        assertAttachmentRejected(createTopic(student, "GENERAL", "T", "B", List.of(foreign)));
    }

    @Test
    void sixAttachmentsIs422() {
        List<UUID> six = new ArrayList<>();
        for (int i = 0; i < 6; i++) six.add(attachment(studentId, "f" + i + ".png"));
        assertAttachmentRejected(createTopic(student, "GENERAL", "T", "B", six));
        var five = createTopic(student, "GENERAL", "T", "B", six.subList(0, 5));
        assertThat(five).hasStatus(201);
        assertThat(TenantApi.<Integer>json(five, "$.posts[0].attachments.length()")).isEqualTo(5);
    }

    @Test
    void outsiderGets404OnEveryEndpoint() {
        String topicId = topic(student, "GENERAL", "Privado");
        String root = rootPost(student, topicId);
        assertThat(listTopics(outsider, "")).hasStatus(404);
        assertThat(createTopic(outsider, "GENERAL", "T", "B", List.of())).hasStatus(404);
        assertThat(openTopic(outsider, topicId)).hasStatus(404);
        assertThat(reply(outsider, topicId, root, "Hola", List.of())).hasStatus(404);
    }

    @Test
    void otherTenantCannotReadTopic() {
        String topicId = topic(student, "GENERAL", "De la institución 1");
        String root = rootPost(student, topicId);
        TestFixtures.ProvisionedTenant other = fixtures.provision("foro-otra");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        // el curso no existe en la otra institución
        assertThat(otherApi.get(otherAdmin, forum() + "/topics/" + topicId)).hasStatus(404);
        assertThat(otherApi.get(otherAdmin, forum() + "/topics")).hasStatus(404);
        // ni a través de un curso propio en el que modera
        String otherCourse = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"X1\",\"fullName\":\"X\"}"), "$.id");
        String otherForum = "/api/tenant/courses/" + otherCourse + "/forum";
        assertThat(otherApi.get(otherAdmin, otherForum + "/topics")).hasStatusOk();
        assertThat(otherApi.get(otherAdmin, otherForum + "/topics/" + topicId)).hasStatus(404);
        assertThat(otherApi.post(otherAdmin, otherForum + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"x\",\"attachmentIds\":[]}".formatted(root))).hasStatus(404);
        assertThat(TenantApi.<List<Object>>json(otherApi.get(otherAdmin, otherForum + "/topics"), "$.items")).isEmpty();
    }

    // ---- utilidades

    private static void assertAttachmentRejected(MvcTestResult r) {
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
    }

    private static String topicCursor(Instant lastActivity) {
        return b64("T||" + micros(lastActivity) + "|" + UUID.randomUUID());
    }

    private static long micros(Instant at) { return ChronoUnit.MICROS.between(Instant.EPOCH, at); }

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
