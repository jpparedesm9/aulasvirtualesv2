package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** El título del aviso de respuesta en un vídeo es cosmético: ningún fallo al resolverlo puede propagarse a la escritura. */
class ForumNotifierVideoTitleTest {

    private final Notifications notifications = mock(Notifications.class);
    private final SpaceStore spaces = mock(SpaceStore.class);
    private final Materials materials = mock(Materials.class);
    private final RespondFirstFilter filter = mock(RespondFirstFilter.class);
    private final UUID courseId = UUID.randomUUID();
    private final UUID itemId = UUID.randomUUID();
    private final UUID topicId = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();
    private final CourseView course = new CourseView(courseId, null, 1L, "C", "Curso", null, "", true, null, null, "NONE", null, false, null);
    private final SpaceView space = new SpaceView(UUID.randomUUID(), courseId, SpaceView.Kind.VIDEO, true, false);
    private ForumNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new ForumNotifier(notifications, mock(Enrollments.class), spaces, materials, filter);
        when(filter.seeingOthers(any(), any(), anyList())).thenAnswer(i -> i.getArgument(2));
        when(spaces.videoItemId(space.id())).thenReturn(Optional.of(itemId));
        when(spaces.videoAnchor(space.id(), topicId)).thenReturn(Optional.of(new SpaceStore.VideoAnchor(itemId, 222)));
    }

    private List<String> reply() {
        notifier.reply(course, space, UUID.randomUUID(), "Ana", topicId, recipient, "3:42");
        ArgumentCaptor<NotificationRequest> sent = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notifications).publish(sent.capture());
        return sent.getValue().params();
    }

    @Test
    void usesTheVideoTitleWhenResolvable() {
        when(materials.canView(courseId)).thenReturn(true);
        when(materials.videoItem(courseId, itemId)).thenReturn(Optional.of(
                new VideoItemView(itemId, UUID.randomUUID(), "Clase 1", MediaProvider.S3, VideoStatus.READY, 600, true)));
        assertThat(reply()).containsExactly("Ana", "Clase 1 · 3:42");
    }

    @Test
    void withoutCourseViewFallsBackToThePlainTime() {
        when(materials.canView(courseId)).thenReturn(false);
        assertThat(reply()).containsExactly("Ana", "3:42");
    }

    @Test
    void anyFailureResolvingTheTitleFallsBackToThePlainTime() {
        when(materials.canView(courseId)).thenReturn(true);
        when(materials.videoItem(courseId, itemId)).thenThrow(new DomainException(ErrorCode.FORBIDDEN));
        assertThat(reply()).containsExactly("Ana", "3:42");
    }
}
