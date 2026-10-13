package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/** API pública de ítems de actividad (FORUM) de {@link Materials}, bajo cada principal. */
@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialActivityItemTest extends MaterialFlowSupport {

    @Autowired Materials materials;
    @Autowired MaterialService service;
    @Autowired ApplicationEvents events;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    private <T> T as(String userId, Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(UUID.fromString(userId), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), action);
    }

    private UUID course() { return UUID.fromString(courseId); }

    private UUID create(String sectionId, String title) {
        return as(teacherId, () -> materials.createActivityItem(course(), UUID.fromString(sectionId), title));
    }

    private ActivityItemView view(String userId, UUID itemId) {
        return as(userId, () -> materials.activityItem(course(), itemId)).orElseThrow();
    }

    private static void assertCode(Runnable r, ErrorCode code) {
        assertThatThrownBy(r::run).isInstanceOf(DomainException.class).extracting(e -> ((DomainException) e).code()).isEqualTo(code);
    }

    @Test
    void teacherCreatesActivityItemInDraftAtEndOfSection() {
        String s = section("Semana 1");
        link(s, "Guía", "https://example.org/guia");
        UUID id = create(s, "  Foro de bienvenida ");
        ActivityItemView v = view(teacherId, id);
        assertThat(v.title()).isEqualTo("Foro de bienvenida");
        assertThat(v.status()).isEqualTo(PublicationStatus.DRAFT);
        assertThat(v.sectionId()).hasToString(s);
        assertThat(v.publishAt()).isNull();
        assertThat(v.visibleToCurrentUser()).isTrue();
        assertThat(itemTitles(teacher, s)).containsExactly("Guía", "Foro de bienvenida");
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[1].kind").toString()).isEqualTo("FORUM");
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[1].position").toString()).isEqualTo("1");
    }

    @Test
    void assignmentKindIsCreatedViewedAndRenamedByItsOwnKindOnly() {
        String s = section("Semana 1");
        UUID id = as(teacherId, () -> materials.createActivityItem(course(), UUID.fromString(s), "Tarea 1", ItemKind.ASSIGNMENT));
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[0].kind").toString()).isEqualTo("ASSIGNMENT");
        assertThat(as(teacherId, () -> materials.activityItem(course(), id, ItemKind.ASSIGNMENT))).isPresent();
        // el tipo FORUM (firma antigua) no ve una tarea, ni al revés
        assertThat(as(teacherId, () -> materials.activityItem(course(), id))).isEmpty();
        UUID forum = create(s, "Foro");
        assertThat(as(teacherId, () -> materials.activityItem(course(), forum, ItemKind.ASSIGNMENT))).isEmpty();
        assertCode(() -> as(teacherId, () -> {
            materials.renameActivityItem(course(), id, "Otra");
            return null;
        }), ErrorCode.NOT_FOUND);
        as(teacherId, () -> {
            materials.renameActivityItem(course(), id, " Tarea renombrada ", ItemKind.ASSIGNMENT);
            return null;
        });
        assertThat(as(teacherId, () -> materials.activityItem(course(), id, ItemKind.ASSIGNMENT)).orElseThrow().title()).isEqualTo("Tarea renombrada");
        assertThat(as(teacherId, () -> materials.liveActivityItem(course(), id, Instant.now(), ItemKind.ASSIGNMENT))).isEmpty();   // borrador
        publishSection(s);
        publishItem(id.toString());
        assertThat(as(teacherId, () -> materials.liveActivityItem(course(), id, Instant.now(), ItemKind.ASSIGNMENT))).isPresent();
        assertThat(as(teacherId, () -> materials.liveActivityItem(course(), id, Instant.now()))).isEmpty();
    }

    @Test
    void nonActivityKindIsRejected() {
        String s = section("Semana 1");
        assertThatThrownBy(() -> as(teacherId, () -> materials.createActivityItem(course(), UUID.fromString(s), "x", ItemKind.PAGE)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ItemKind.FORUM.isActivity()).isTrue();
        assertThat(ItemKind.ASSIGNMENT.isActivity()).isTrue();
        assertThat(ItemKind.VIDEO.isActivity()).isFalse();
    }

    @Test
    void titleIsValidated() {
        String s = section("Semana 1");
        assertCode(() -> create(s, " "), ErrorCode.VALIDATION);
        assertThat(view(teacherId, create(s, "x".repeat(300))).title()).hasSize(255);
    }

    @Test
    void studentCannotCreateActivityItem() {
        String s = section("Semana 1");
        assertCode(() -> as(studentId, () -> materials.createActivityItem(course(), UUID.fromString(s), "Foro")), ErrorCode.FORBIDDEN);
        assertCode(() -> as(outsiderId, () -> materials.createActivityItem(course(), UUID.fromString(s), "Foro")), ErrorCode.FORBIDDEN);
        assertThat(itemTitles(teacher, s)).isEmpty();
    }

    @Test
    void sectionOfAnotherCourseIs404() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + other + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        assertCode(() -> as(teacherId, () -> materials.createActivityItem(course(), UUID.fromString(foreign), "Foro")), ErrorCode.NOT_FOUND);
        assertCode(() -> as(teacherId, () -> materials.createActivityItem(course(), UUID.randomUUID(), "Foro")), ErrorCode.NOT_FOUND);
    }

    @Test
    void draftActivityIsNotVisibleToStudent() {
        String s = section("Semana 1");
        publishSection(s);
        UUID id = create(s, "Foro");
        assertThat(view(studentId, id).visibleToCurrentUser()).isFalse();
        assertThat(view(teacherId, id).visibleToCurrentUser()).isTrue();
    }

    @Test
    void publishedActivityIsVisible() {
        String s = section("Semana 1");
        publishSection(s);
        UUID id = create(s, "Foro");
        publishItem(id.toString());
        ActivityItemView v = view(studentId, id);
        assertThat(v.status()).isEqualTo(PublicationStatus.PUBLISHED);
        assertThat(v.visibleToCurrentUser()).isTrue();

        // sección en borrador o programada: el ítem publicado no se ve
        String draft = section("Borrador");
        UUID inDraft = create(draft, "Foro 2");
        publishItem(inDraft.toString());
        assertThat(view(studentId, inDraft).visibleToCurrentUser()).isFalse();
        String soon = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        assertThat(api.put(teacher, "/api/tenant/sections/" + draft + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        assertThat(view(studentId, inDraft).visibleToCurrentUser()).isFalse();
        assertThat(view(teacherId, inDraft).visibleToCurrentUser()).isTrue();
    }

    @Test
    void scheduledActivityBecomesVisibleWhenDue() {
        String s = section("Semana 1");
        publishSection(s);
        UUID id = create(s, "Foro");
        String soon = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        assertThat(api.put(teacher, "/api/tenant/items/" + id + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();
        ActivityItemView before = view(studentId, id);
        assertThat(before.status()).isEqualTo(PublicationStatus.SCHEDULED);
        assertThat(before.publishAt()).isNotNull();
        assertThat(before.visibleToCurrentUser()).isFalse();

        backdate("course_item", id.toString());
        assertThat(TenantContext.runAs(t.tenantId(), () -> service.publishDue(Instant.now()))).isEqualTo(1);
        ActivityItemView after = view(studentId, id);
        assertThat(after.status()).isEqualTo(PublicationStatus.PUBLISHED);
        assertThat(after.visibleToCurrentUser()).isTrue();
    }

    @Test
    void renameChangesTitleOnlyForEditors() {
        String s = section("Semana 1");
        UUID id = create(s, "Foro");
        as(teacherId, () -> { materials.renameActivityItem(course(), id, " Debate "); return null; });
        assertThat(view(teacherId, id).title()).isEqualTo("Debate");
        assertCode(() -> as(studentId, () -> { materials.renameActivityItem(course(), id, "Hack"); return null; }), ErrorCode.FORBIDDEN);
        assertCode(() -> as(teacherId, () -> { materials.renameActivityItem(course(), id, " "); return null; }), ErrorCode.VALIDATION);
        assertThat(view(teacherId, id).title()).isEqualTo("Debate");
        // solo FORUM
        UUID l = UUID.fromString(link(s, "Guía", "https://example.org/guia"));
        assertCode(() -> as(teacherId, () -> { materials.renameActivityItem(course(), l, "X"); return null; }), ErrorCode.NOT_FOUND);
        assertThat(itemTitles(teacher, s)).containsExactly("Debate", "Guía");
    }

    @Test
    void activityItemIsEmptyForOtherKindsOtherCoursesAndOutsiders() {
        String s = section("Semana 1");
        UUID l = UUID.fromString(link(s, "Guía", "https://example.org/guia"));
        UUID id = create(s, "Foro");
        assertThat(as(teacherId, () -> materials.activityItem(course(), l))).isEmpty();
        assertThat(as(teacherId, () -> materials.activityItem(course(), UUID.randomUUID()))).isEmpty();
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacherId))).hasStatus(201);
        assertThat(as(teacherId, () -> materials.activityItem(UUID.fromString(other), id))).isEmpty();
        assertThatThrownBy(() -> as(outsiderId, () -> materials.activityItem(course(), id))).isInstanceOf(DomainException.class);
    }

    @Test
    void deletingActivityItemPublishesItemDeletedWithForumKind() {
        String s = section("Semana 1");
        UUID a = create(s, "Foro A");
        UUID b = create(s, "Foro B");
        assertThat(api.delete(teacher, "/api/tenant/items/" + a)).hasStatus(204);
        assertThat(events.stream(ItemDeleted.class).toList()).singleElement().satisfies(e -> {
            assertThat(e.courseId()).isEqualTo(course());
            assertThat(e.itemId()).isEqualTo(a);
            assertThat(e.kind()).isEqualTo(ItemKind.FORUM);
        });
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[0].position").toString()).isEqualTo("0");
        assertThat(as(teacherId, () -> materials.activityItem(course(), a))).isEmpty();
        assertThat(as(teacherId, () -> materials.activityItem(course(), b))).isPresent();
    }

    @Test
    void forumItemsCanBeMovedBetweenSections() {
        String s1 = section("Uno");
        String s2 = section("Dos");
        UUID id = create(s1, "Foro");
        assertThat(api.post(teacher, "/api/tenant/items/" + id + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(s2))).hasStatusOk();
        assertThat(view(teacherId, id).sectionId()).hasToString(s2);
    }

    @Test
    void materialOutlineShowsForumItemsToStudentsOnlyWhenPublished() {
        String s = section("Semana 1");
        publishSection(s);
        UUID id = create(s, "Foro");
        assertThat(itemTitles(student, s)).isEmpty();
        assertThat(TenantApi.<List<Object>>json(getMaterial(student, true), "$.sections[0].items[*].title")).isEmpty();
        assertThat(itemTitles(teacher, s)).containsExactly("Foro");
        publishItem(id.toString());
        assertThat(TenantApi.<List<Object>>json(getMaterial(student, false), "$.sections[0].items[*].title")).containsExactly("Foro");
        assertThat(TenantApi.json(getMaterial(student, false), "$.sections[0].items[0].kind").toString()).isEqualTo("FORUM");
        assertThat(api.put(teacher, "/api/tenant/items/" + id + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(getMaterial(student, false), "$.sections[0].items[*].title")).isEmpty();
    }

    @Test
    void forumItemHasNoFileOrPlayback() {
        String s = section("Semana 1");
        publishSection(s);
        UUID id = create(s, "Foro");
        publishItem(id.toString());
        assertThat(api.get(teacher, "/api/tenant/items/" + id + "/file")).hasStatus(404);
        assertThat(api.get(student, "/api/tenant/items/" + id + "/playback")).hasStatus(404);
    }
}
