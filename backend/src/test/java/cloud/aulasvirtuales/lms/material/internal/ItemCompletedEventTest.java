package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemCompleted;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/** {@link ItemCompleted} se publica una sola vez, al pasar un ítem de no completado a completado (a mano, por umbral o por participar). */
@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class ItemCompletedEventTest extends MaterialFlowSupport {

    @Autowired ApplicationEvents events;
    @Autowired ProgressRecorder recorder;

    String video, reading;

    @BeforeEach
    void content() {
        String section = section("Unidad 1");
        publishSection(section);
        video = youtube(section, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        reading = link(section, "Lectura", "https://example.com");
        publishItem(video);
        publishItem(reading);
        events.clear();
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    void complete(String item) { assertThat(api.post(student, base() + "/items/" + item + "/progress/complete", "{}")).hasStatusOk(); }

    void uncomplete(String item) { assertThat(api.delete(student, base() + "/items/" + item + "/progress/complete")).hasStatusOk(); }

    void beat(String item, int delta, int position, int duration) {
        assertThat(api.put(student, base() + "/items/" + item + "/progress",
                "{\"deltaSeconds\":%d,\"position\":%d,\"duration\":%d}".formatted(delta, position, duration))).hasStatusOk();
    }

    List<ItemCompleted> published() { return events.stream(ItemCompleted.class).toList(); }

    ItemCompleted expected(String item) {
        return new ItemCompleted(UUID.fromString(courseId), UUID.fromString(item), UUID.fromString(studentId));
    }

    @Test
    void manualCompletionPublishesOnce() {
        complete(reading);
        complete(reading);   // ya completado: no hay transición

        assertThat(published()).containsExactly(expected(reading));
    }

    @Test
    void videoThresholdPublishesOnce() {
        beat(video, 5, 5, 100);   // lejos del umbral
        assertThat(published()).isEmpty();

        beat(video, 30, 10, 10);   // duración 10 s: alcanza el umbral
        beat(video, 30, 10, 10);   // ya completado
        complete(video);           // marcar a mano un completado tampoco es transición

        assertThat(published()).containsExactly(expected(video));
    }

    @Test
    void activityParticipationPublishesOnce() {
        UUID user = UUID.fromString(studentId), course = UUID.fromString(courseId), item = UUID.fromString(reading);
        TenantContext.runAs(t.tenantId(), () -> {
            recorder.activityParticipated(user, course, item);
            recorder.activityParticipated(user, course, item);
        });

        assertThat(published()).containsExactly(expected(reading));
    }

    @Test
    void uncompletingDoesNotPublishButCompletingAgainDoes() {
        complete(reading);
        uncomplete(reading);
        uncomplete(reading);
        assertThat(published()).containsExactly(expected(reading));

        complete(reading);
        assertThat(published()).containsExactly(expected(reading), expected(reading));
    }
}
