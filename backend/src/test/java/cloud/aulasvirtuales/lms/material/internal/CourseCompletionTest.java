package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** La puerta que usa el certificado: qué ítems cuentan como obligatorios en un instante y quién los completó. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class CourseCompletionTest extends MaterialFlowSupport {

    @Autowired CourseCompletion completion;
    @Autowired ProgressRecorder recorder;

    private UUID course() { return UUID.fromString(courseId); }

    private String insertRaw(String sectionId, String kind, String title, int position, String pageCols) {
        String id = UUID.randomUUID().toString();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, status, publish_at%s)
                VALUES (?::uuid, ?, ?::uuid, ?::uuid, ?, ?, ?, 'PUBLISHED', now() - interval '1 minute'%s)""".formatted(
                        pageCols.isEmpty() ? "" : ", page_html, page_doc", pageCols.isEmpty() ? "" : ", '<p>x</p>', '{}'::jsonb"),
                id, t.tenantId(), courseId, sectionId, kind, title, position));
        return id;
    }

    @Test
    void onlyLiveRequiredNonPageItemsCount() {
        String live = section("Unidad 1");
        publishSection(live);
        String video = youtube(live, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        publishItem(video);
        String page = insertRaw(live, "PAGE", "Página", 50, "page");
        String draftLink = link(live, "Borrador", "https://example.org/b");
        String assignment = insertRaw(live, "ASSIGNMENT", "Tarea", 51, "");
        assertThat(api.put(teacher, "/api/tenant/items/" + assignment + "/required-for-certificate", "{\"required\":false}")).hasStatusOk();
        String file = uploadFile(live, "apuntes.pdf", "application/pdf", new byte[]{1, 2, 3});
        Instant soon = Instant.now().plus(1, ChronoUnit.HOURS);
        assertThat(api.put(teacher, "/api/tenant/items/" + file + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon))).hasStatusOk();

        String draftSection = section("Unidad 2");
        String hidden = link(draftSection, "En sección oculta", "https://example.org/h");
        publishItem(hidden);

        Instant now = Instant.now();
        List<CourseCompletion.RequiredItem> atNow = TenantContext.runAs(t.tenantId(), () -> completion.requiredLiveItems(course(), now));
        assertThat(atNow).extracting(r -> r.itemId().toString()).containsExactly(video);
        assertThat(atNow.get(0)).satisfies(r -> {
            assertThat(r.kind()).isEqualTo(ItemKind.VIDEO);
            assertThat(r.sectionId().toString()).isEqualTo(live);
        });

        List<CourseCompletion.RequiredItem> later = TenantContext.runAs(t.tenantId(),
                () -> completion.requiredLiveItems(course(), now.plus(2, ChronoUnit.HOURS)));
        assertThat(later).extracting(r -> r.itemId().toString()).containsExactly(video, file);
        assertThat(later).extracting(CourseCompletion.RequiredItem::sectionPosition).isSorted();
        assertThat(later).extracting(CourseCompletion.RequiredItem::position).isSorted();
        assertThat(page).isNotBlank();
        assertThat(draftLink).isNotBlank();
    }

    @Test
    void completedItemsByUser() {
        String s = section("Unidad 1");
        UUID a = UUID.fromString(link(s, "A", "https://example.org/a"));
        UUID b = UUID.fromString(link(s, "B", "https://example.org/b"));
        UUID u1 = UUID.fromString(studentId);
        UUID u2 = UUID.fromString(teacherId);
        UUID u3 = UUID.fromString(outsiderId);
        TenantContext.runAs(t.tenantId(), () -> {
            recorder.activityParticipated(u1, course(), a);
            recorder.activityParticipated(u1, course(), b);
            recorder.activityParticipated(u2, course(), b);
            return null;
        });

        Map<UUID, Set<UUID>> done = TenantContext.runAs(t.tenantId(), () -> completion.completedItems(course(), List.of(u1, u2, u3)));
        assertThat(done.get(u1)).containsExactlyInAnyOrder(a, b);
        assertThat(done.get(u2)).containsExactly(b);
        assertThat(done).containsKey(u3);
        assertThat(done.get(u3)).isEmpty();
    }
}
